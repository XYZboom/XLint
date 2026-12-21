package com.github.tnoalex.runner

import com.github.tnoalex.formatter.FormatterTypeEnum
import com.github.tnoalex.formatter.Reporter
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
import io.github.xyzboom.xlint.analysis.NullabilityFact
import io.github.xyzboom.xlint.analysis.SnapshotFileAdapter
import io.github.xyzboom.xlint.skeleton.KotlinDeclarationSkeletonGenerator
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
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
        val rawClasspath = config.classpath.map { Path.of(it) }
        val configuredFacts = loadConfiguredFacts(config)
        val overlay = NullabilityOverlayClasspath.prepare(
            classpath = rawClasspath,
            facts = configuredFacts,
            cache = NullabilityOverlayCache(
                config.overlayCacheDir?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
                    ?: NullabilityOverlayClasspath.defaultCacheDir()
            ),
        )
        val effectiveClasspath = overlay.classpath
        if (overlay.overlaidEntries > 0 || overlay.stubJar != null) {
            println(
                "XLint nullability stub: ${overlay.overlaidEntries}/${rawClasspath.size} classpath entries, " +
                    "${overlay.annotationsWritten} total annotations, ${overlay.cacheHits} cache hits" +
                    (overlay.stubJar?.let { ", extra stub jar $it" } ?: "")
            )
        }
        val compilerSpec = KotlinCompilerSpec(
            srcPath = primaryRoot,
            classpath = effectiveClasspath,
            jdkHome = config.jdkHome?.let { Path.of(it) }
                ?: Path.of(System.getProperty("java.home")),
            apiVersion = config.apiVersion,
            languageVersion = config.languageVersion,
            jvmTarget = config.jvmTarget,
            kotlinStdLibPath = config.kotlinStdLibPath?.let { Path.of(it) }
                ?: defaultKotlinStdLibPath(),
            disableCompilerLog = true,
            jdkStubJar = overlay.stubJar,
        )
        val formatterSpec = FormatterSpec(
            srcPathPrefix = config.sourcePathPrefix?.let { Path.of(it).toFile().canonicalPath }
                ?: primaryRoot.toFile().canonicalPath,
            resultOutPath = Path.of(config.resultOutPath),
            resultOutPrefix = config.resultOutPrefix,
            resultFormat = parseEnum<FormatterTypeEnum>(config.resultFormats.firstOrNull() ?: "JSON"),
        )
        val enabledProcessors = config.enabledProcessors
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val disabledProcessors = config.disabledProcessors
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        require(enabledProcessors.isEmpty() || disabledProcessors.isEmpty()) {
            "enabledProcessors and disabledProcessors are mutually exclusive"
        }
        val analyzerSpec = AnalyzerSpec(
            majorLang = config.majorLang,
            withLang = config.withLang,
            extendRulePath = config.extendRulePath?.let(::File),
            severityLevel = parseEnum(config.severityLevel),
            confidenceLevel = parseEnum(config.confidenceLevel),
            kotlinCompilerSpec = compilerSpec,
            formatterSpec = formatterSpec,
            launchEnvironment = com.github.tnoalex.foundation.LaunchEnvironment.CLI,
            debugSpec = DebugSpec(
                disableAnyElse = enabledProcessors,
                enableAnyElse = disabledProcessors,
            ),
            includeFiles = config.includeFiles,
        )

        val javaKotlinStubJar = if (hasSourceWithExtension(roots, ".kt") && hasSourceWithExtension(roots, ".java")) {
            generateKotlinStubJar(compilerSpec, roots)
        } else {
            null
        }
        val compiler = StandaloneCompilerEnvironmentContext(
            compilerSpec,
            roots.drop(1),
            javaKotlinStubJar,
        )
        val backendConfig = if (config.useNullabilityQuery) {
            config.nullability.toBackendConfig()
        } else {
            NullabilityBackendConfig()
        }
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

    private fun hasSourceWithExtension(roots: List<Path>, extension: String): Boolean {
        return roots.any { root ->
            if (!Files.exists(root)) return@any false
            if (Files.isRegularFile(root)) return@any root.fileName.toString().endsWith(extension)
            Files.walk(root).use { paths ->
                paths.anyMatch { Files.isRegularFile(it) && it.fileName.toString().endsWith(extension) }
            }
        }
    }

    private fun generateKotlinStubJar(compilerSpec: KotlinCompilerSpec, roots: List<Path>): Path? {
        var output: Path? = null
        return try {
            output = Files.createTempFile("xlint-kotlin-stub-", ".jar").toAbsolutePath().normalize()
            KotlinDeclarationSkeletonGenerator.generate(
                compilerSpec = compilerSpec,
                outputJar = output,
                additionalSourceRoots = roots.drop(1),
            )
            output.toFile().deleteOnExit()
            output
        } catch (e: Exception) {
            output?.let { runCatching { Files.deleteIfExists(it) } }
            System.err.println("XLint: unable to generate Kotlin stub bytecode for Java analysis: ${e.message}")
            null
        }
    }

    private fun loadConfiguredFacts(config: XLintRunConfig): List<NullabilityFact> {
        val options = ArrayList<Map<String, String>>()
        options += config.nullability.defaultBackend.options
        options += config.nullability.scopedBackends.values.map { it.options }
        val paths = LinkedHashSet<Path>()
        for (optionMap in options) {
            for (key in SNAPSHOT_OPTION_KEYS) {
                val raw = optionMap[key]?.trim().orEmpty()
                if (raw.isEmpty()) continue
                if (key == "file") {
                    paths.add(Path.of(raw))
                } else {
                    raw.split(File.pathSeparatorChar)
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .mapTo(paths) { Path.of(it) }
                }
            }
        }
        val facts = ArrayList<NullabilityFact>()
        for (path in paths) {
            if (!Files.isRegularFile(path)) continue
            try {
                facts += SnapshotFileAdapter(mapOf("file" to path.toString()))
                    .loadSnapshot()
                    .facts
            } catch (e: Exception) {
                throw IllegalStateException("Unable to read nullability snapshot $path", e)
            }
        }
        return facts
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

    private val SNAPSHOT_OPTION_KEYS = listOf(
        "file",
        "libraryFiles",
        "dependencySourceFiles",
        "libraryModelFiles",
    )
}
