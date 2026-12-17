package com.github.tnoalex.runner

import com.github.tnoalex.config.ConfigParser
import com.github.tnoalex.formatter.FormatterTypeEnum
import com.github.tnoalex.formatter.Reporter
import com.github.tnoalex.foundation.ApplicationContext
import com.github.tnoalex.foundation.bean.container.DefaultBeanContainerScanner
import com.github.tnoalex.foundation.bean.container.SimpleSingletonBeanContainer
import com.github.tnoalex.foundation.bean.handler.DefaultBeanHandlerScanner
import com.github.tnoalex.foundation.bean.register.DefaultBeanRegisterDistributor
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.Severity
import com.github.tnoalex.parser.StandaloneCompilerEnvironmentContext
import com.github.tnoalex.specs.AnalyzerSpec
import com.github.tnoalex.specs.DebugSpec
import com.github.tnoalex.specs.FormatterSpec
import com.github.tnoalex.specs.KotlinCompilerSpec
import com.github.tnoalex.utils.StdOutErrWrapper
import com.google.gson.Gson
import io.github.xyzboom.xlint.XLintApplication
import io.github.xyzboom.xlint.analysis.JavaNullabilityScope
import io.github.xyzboom.xlint.analysis.NullabilityBackendConfig
import io.github.xyzboom.xlint.analysis.NullabilityBackendRegistry
import io.github.xyzboom.xlint.analysis.NullabilityBackendSpec
import java.io.File
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.system.exitProcess

/**
 * Direct XLint core entry point for build-tool integrations.
 *
 * The Gradle plugin writes an [XLintRunConfig] JSON file and launches this
 * runner in a separate JVM. The runner constructs XLint's compiler environment,
 * analysis application and reporter directly, without building CLI arguments.
 */
object XLintRunner {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val configPath = System.getenv("XLINT_RUN_CONFIG")
                ?: args.firstOrNull()
                ?: error("Missing XLint run config path (XLINT_RUN_CONFIG or first argument)")
            val config = Gson().fromJson(File(configPath).readText(), XLintRunConfig::class.java)
            run(config)
            // KAA/IntelliJ background threads may keep the JVM alive after the run.
            exitProcess(0)
        } catch (t: Throwable) {
            t.printStackTrace()
            exitProcess(1)
        }
    }

    @JvmStatic
    fun run(config: XLintRunConfig) {
        val consoleOut = System.out
        StdOutErrWrapper.init()
        val roots = (config.sourcePaths.ifEmpty { listOf(config.sourcePath) }).map { Path.of(it) }
        val primaryRoot = roots.first()
        val compilerSpec = KotlinCompilerSpec(
            srcPath = primaryRoot,
            classpath = config.classpath.map { Path.of(it) },
            jdkHome = config.jdkHome?.let { Path.of(it) }
                ?: Path.of(System.getProperty("java.home")),
            apiVersion = config.apiVersion,
            languageVersion = config.languageVersion,
            jvmTarget = config.jvmTarget,
            kotlinStdLibPath = config.kotlinStdLibPath?.let { Path.of(it) }
                ?: defaultKotlinStdLibPath(),
            disableCompilerLog = true,
        )
        val formatterSpec = FormatterSpec(
            srcPathPrefix = config.sourcePathPrefix?.let { Path.of(it).toFile().canonicalPath }
                ?: primaryRoot.toFile().canonicalPath,
            resultOutPath = Path.of(config.resultOutPath),
            resultOutPrefix = config.resultOutPrefix,
            resultFormat = parseEnum<FormatterTypeEnum>(config.resultFormats.firstOrNull() ?: "JSON"),
        )
        val analyzerSpec = AnalyzerSpec(
            majorLang = config.majorLang,
            withLang = config.withLang,
            extendRulePath = config.extendRulePath?.let(::File),
            severityLevel = parseEnum(config.severityLevel),
            confidenceLevel = parseEnum(config.confidenceLevel),
            kotlinCompilerSpec = compilerSpec,
            formatterSpec = formatterSpec,
            launchEnvironment = com.github.tnoalex.foundation.LaunchEnvironment.CLI,
            debugSpec = DebugSpec(),
            includeFiles = config.includeFiles,
        )

        val compiler = StandaloneCompilerEnvironmentContext(compilerSpec, roots.drop(1))
        // Some legacy processors still resolve beans through ApplicationContext.
        initLegacyApplication(analyzerSpec)
        val backendConfig = config.nullability.toBackendConfig()
        // NullAwayAnnotator is build-driven; expose its backend only in the Gradle runner.
        val backend = NullabilityBackendRegistry.default()
            .withProviders(NullAwayNullabilityBackendProvider)
            .create(backendConfig, environment = compiler)
        val application = XLintApplication(analyzerSpec, compiler, backend)
        val context = application.run()
        if (config.resultFormats.isNotEmpty()) {
            for (format in config.resultFormats) {
                val reportSpec = formatterSpec.copy(resultFormat = parseEnum<FormatterTypeEnum>(format))
                Reporter(reportSpec, context).report()
            }
        }
        if (config.consoleReport) {
            ConsoleReporter.report(context, consoleOut)
        }
    }

    private fun XLintNullabilityConfig.toBackendConfig(): NullabilityBackendConfig {
        val defaultSpec = NullabilityBackendSpec(defaultBackend.id, defaultBackend.options)
        val scoped = LinkedHashMap<JavaNullabilityScope, NullabilityBackendSpec>()
        for ((scopeName, spec) in scopedBackends) {
            val scope = JavaNullabilityScope.fromCliValue(scopeName)
                ?: throw IllegalArgumentException(
                    "Unknown nullability backend scope '$scopeName'. " +
                        "Available scopes: ${JavaNullabilityScope.entries.joinToString { it.cliValue }}"
                )
            scoped[scope] = NullabilityBackendSpec(spec.id, spec.options)
        }
        return NullabilityBackendConfig(defaultSpec, scoped)
    }

    private fun defaultKotlinStdLibPath(): Path {
        val location = CharRange::class.java.protectionDomain?.codeSource?.location
            ?: error("Unable to locate kotlin-stdlib on the XLint runtime classpath")
        return Path.of(location.toURI())
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String): T {
        return enumValues<T>().firstOrNull { it.name.equals(raw, ignoreCase = true) }
            ?: throw IllegalArgumentException(
                "Unknown ${T::class.simpleName} '$raw'. Available: " +
                    enumValues<T>().joinToString { it.name }
            )
    }

    private fun initLegacyApplication(analyzerSpec: AnalyzerSpec) {
        val executorPool = Executors.newFixedThreadPool(2)
        val compilerThread = Callable {
            Thread.currentThread().name = "compilerThread"
            StandaloneCompilerEnvironmentContext(analyzerSpec.kotlinCompilerSpec!!)
        }
        val containerThread = Runnable {
            Thread.currentThread().name = "containerThread"
            val configParser = ConfigParser()
            configParser.extendRules = analyzerSpec.extendRulePath

            ApplicationContext.addBeanRegisterDistributor(listOf(DefaultBeanRegisterDistributor()))
            ApplicationContext.addBeanContainerScanner(listOf(DefaultBeanContainerScanner()))
            ApplicationContext.addBeanHandlerScanner(listOf(DefaultBeanHandlerScanner()))

            ApplicationContext.addBean(
                configParser.javaClass.simpleName,
                configParser,
                SimpleSingletonBeanContainer,
            )
            ApplicationContext.init()
        }
        val future = executorPool.submit(compilerThread)
        executorPool.submit(containerThread).get()
        val compiler = future.get()
        executorPool.shutdown()
        ApplicationContext.addBean(
            compiler.javaClass.simpleName,
            compiler,
            SimpleSingletonBeanContainer,
        )
    }
}
