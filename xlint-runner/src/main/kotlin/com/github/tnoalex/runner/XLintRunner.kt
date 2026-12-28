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
import io.github.xyzboom.xlint.XLintApplication
import io.github.xyzboom.xlint.skeleton.KotlinDeclarationSkeletonGenerator
import io.github.xyzboom.xlint.skeleton.KotlinDeclarationSkeletonGenerator.SkeletonResult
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
            val config = XLintRunConfigIO.read(Path.of(configPath))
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
        val stubJars = config.stubJars.map { Path.of(it) }
        val stubResult = StubClasspathBuilder.prepare(
            classpath = rawClasspath,
            stubJars = stubJars,
            cacheDir = config.overlayCacheDir?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
                ?: StubClasspathBuilder.defaultCacheDir(),
        )
        val effectiveClasspath = stubResult.classpath
        val manifestPath = Path.of(config.resultOutPath).toAbsolutePath().parent
            ?.resolve("xlint-kaa-input-manifest.json")
        if (manifestPath != null) {
            StubClasspathBuilder.writeInputManifest(manifestPath, roots, rawClasspath, stubResult, stubJars)
            println("XLint KAA input manifest: $manifestPath")
        }
        for (warning in stubResult.shadowWarnings) println(warning)
        println(
            "XLint stub classpath: ${stubResult.stubbedEntries}/${rawClasspath.size} entries stubbed, " +
                "${stubResult.annotatedClasses} annotated classes, ${stubResult.cacheHits} cache hits" +
                (stubResult.sdkStubJar?.let { ", sdk stub $it" } ?: "")
        )
        if (stubResult.stubJarOrigins.isNotEmpty()) {
            val originSummary = stubResult.stubJarOrigins.values
                .groupingBy { it.marker }
                .eachCount()
                .toSortedMap()
                .entries
                .joinToString(", ") { "${it.key}=${it.value}" }
            println("XLint stub jar origins: $originSummary")
        }
        for (override in stubResult.stubOriginOverrides) {
            println("XLint stub origin precedence: $override")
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
            jdkStubJar = stubResult.sdkStubJar,
        )
        val analysisCacheKey = if (config.resultOutPath.isNotBlank()) {
            AnalysisCache.key(config, roots, rawClasspath, stubJars, stubResult)
        } else {
            null
        }
        val analysisCacheRoot = AnalysisCache.defaultRoot(config)
        if (analysisCacheKey != null) {
            val cached = AnalysisCache.lookup(analysisCacheRoot, analysisCacheKey)
            if (cached != null) {
                if (config.resultFormats.isNotEmpty()) {
                    AnalysisCache.restore(cached, Path.of(config.resultOutPath))
                }
                AnalysisCache.readConsole(cached)?.let { if (config.consoleReport) consoleOut.print(it) }
                println("XLint KAA analysis cache hit: $analysisCacheKey")
                return
            }
        }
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

        val kotlinSkeleton = if (hasSourceWithExtension(roots, ".kt") && hasSourceWithExtension(roots, ".java")) {
            generateKotlinStubJar(compilerSpec, roots)
        } else {
            null
        }
        val compiler = StandaloneCompilerEnvironmentContext(
            compilerSpec,
            roots.drop(1),
            kotlinSkeleton?.outputJar,
        )
        val application = XLintApplication(analyzerSpec, compiler)
        val context = application.run(kotlinSkeleton)
        if (config.resultFormats.isNotEmpty()) {
            for (format in config.resultFormats) {
                val reportSpec = formatterSpec.copy(resultFormat = parseEnum<FormatterTypeEnum>(format))
                Reporter(reportSpec, context).report()
            }
        }
        var consoleText: String? = null
        if (config.consoleReport) {
            val buffer = java.io.ByteArrayOutputStream()
            java.io.PrintStream(buffer, true, "UTF-8").use { stream ->
                ConsoleReporter.report(context, stream)
            }
            consoleText = buffer.toString("UTF-8")
            consoleOut.print(consoleText)
        }
        if (analysisCacheKey != null) {
            val resultDir = if (config.resultFormats.isNotEmpty() && config.resultOutPath.isNotBlank()) {
                Path.of(config.resultOutPath)
            } else null
            AnalysisCache.store(analysisCacheRoot, analysisCacheKey, resultDir, consoleText)
            println("XLint stored KAA analysis cache: $analysisCacheKey")
        }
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

    private fun generateKotlinStubJar(compilerSpec: KotlinCompilerSpec, roots: List<Path>): SkeletonResult? {
        var output: Path? = null
        return try {
            output = Files.createTempFile("xlint-kotlin-stub-", ".jar").toAbsolutePath().normalize()
            val skeleton = KotlinDeclarationSkeletonGenerator.generate(
                compilerSpec = compilerSpec,
                outputJar = output,
                additionalSourceRoots = roots.drop(1),
            )
            output.toFile().deleteOnExit()
            skeleton
        } catch (e: Exception) {
            output?.let { runCatching { Files.deleteIfExists(it) } }
            System.err.println("XLint: unable to generate Kotlin stub bytecode for Java analysis: ${e.message}")
            null
        }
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

}
