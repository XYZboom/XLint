package io.github.xyzboom.xlint.maven

import com.github.tnoalex.runner.XLintRunConfig
import com.github.tnoalex.runner.XLintRunConfigIO
import org.apache.maven.execution.MavenSession
import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.plugin.descriptor.PluginDescriptor
import org.apache.maven.project.MavenProject
import java.io.File
import java.nio.file.Files

/**
 * Runs XLint analysis for the current Maven module.
 *
 * The Mojo only collects Maven inputs and configuration, writes the shared
 * [XLintRunConfig] JSON and launches `xlint-runner` in a separate JVM. Compiler
 * analysis, reports, the annotated-stub classpath pipeline and caches all stay
 * in the shared runner.
 */
class XLintCheckMojo : AbstractMojo() {
    @JvmField var project: MavenProject? = null
    @JvmField var session: MavenSession? = null
    @JvmField var plugin: PluginDescriptor? = null
    @JvmField var runnerJar: File? = null
    @JvmField var javaHome: File? = null
    @JvmField var maxHeap: String? = null
    @JvmField var skip: Boolean? = null
    @JvmField var sourceRoots: List<String>? = null
    @JvmField var includeFiles: List<String>? = null
    @JvmField var formats: List<String>? = null
    @JvmField var outputDirectory: File? = null
    @JvmField var confidenceLevel: String? = null
    @JvmField var severityLevel: String? = null
    @JvmField var enabledProcessors: List<String>? = null
    @JvmField var disabledProcessors: List<String>? = null
    @JvmField var consoleReport: Boolean? = null
    @JvmField var overlayCacheDir: File? = null
    @JvmField var languageVersion: String? = null
    @JvmField var apiVersion: String? = null
    @JvmField var jvmTarget: String? = null
    @JvmField var kotlinStdLibPath: File? = null
    @JvmField var extendRulePath: File? = null
    @JvmField var stubJars: List<File>? = null
    @JvmField var libraryModels: Boolean? = null
    @JvmField var libraryModelsStubJar: File? = null
    @JvmField var libraryModelsLookupClasspath: List<File>? = null
    @JvmField var libraryModelsJSpecifyJdkAstubx: File? = null
    @JvmField var includeDefaultStubs: Boolean? = null
    @JvmField var includeReactorStubs: Boolean? = null

    override fun execute() {
        if (skip == true) {
            log.info("Skipping XLint analysis (xlint.skip=true)")
            return
        }
        val mavenProject = project ?: throw MojoExecutionException("No Maven project injected")
        val basedir = mavenProject.basedir ?: throw MojoExecutionException("Maven project has no basedir")
        val configuredRoots = XLintMavenInputs.collectSourceRoots(mavenProject, sourceRoots, basedir)
        val sources = XLintMavenInputs.analyze(configuredRoots)
        if (sources.roots.isEmpty()) {
            log.info("XLint: no source roots found for ${mavenProject.artifactId}, skipping")
            return
        }
        val resultDir = outputDirectory?.let { resolveAgainst(basedir, it) }
            ?: File(mavenProject.build.directory, "reports/xlint")
        Files.createDirectories(resultDir.toPath())
        val formats = formats?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
            ?: listOf("JSON")
        val enabledProcessors = enabledProcessors.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        val disabledProcessors = disabledProcessors.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        if (enabledProcessors.isNotEmpty() && disabledProcessors.isNotEmpty()) {
            throw MojoFailureException(
                "XLint enabledProcessors and disabledProcessors are mutually exclusive"
            )
        }

        val runner = XLintMavenRunner(plugin, runnerJar, javaHome, maxHeap)
        val resolvedStubJars = LinkedHashMap<String, File>()
        XLintMavenInputs.resolveExistingFiles(basedir, stubJars, "XLint stub JAR")
            .forEach { resolvedStubJars[it.absolutePath] = it }
        if (libraryModels != false) {
            val modelsStub = libraryModelsStubJar?.takeIf { it.path.isNotBlank() }
                ?.let { resolveAgainst(basedir, it) }
                ?: XLintLibraryModelsSupport.defaultOutput(File(mavenProject.build.directory))
            val lookupClasspath = XLintMavenInputs.collectLibraryLookupClasspath(
                mavenProject,
                basedir,
                libraryModelsLookupClasspath,
            )
            val astubx = libraryModelsJSpecifyJdkAstubx?.let { file ->
                val resolved = file.canonicalFile
                if (!resolved.isFile) {
                    throw MojoExecutionException(
                        "XLint jspecify-jdk.astubx not found: ${resolved.absolutePath}"
                    )
                }
                resolved
            }
            XLintLibraryModelsSupport.generate(
                runner = runner,
                output = modelsStub,
                workDir = basedir,
                log = log,
                lookupClasspath = lookupClasspath,
                jspecifyJdkAstubx = astubx,
            )
            resolvedStubJars[modelsStub.absolutePath] = modelsStub
        }

        if (includeDefaultStubs != false) {
            XLintMavenInputs.collectDefaultStubJars(
                mavenProject,
                session,
                includeReactorStubs != false,
            ).forEach { resolvedStubJars[it.absolutePath] = it }
        }

        val config = XLintRunConfig(
            sourcePaths = sources.roots.map { it.absolutePath },
            sourcePathPrefix = basedir.canonicalPath,
            majorLang = sources.majorLanguage,
            withLang = sources.withLanguage,
            sourcePath = sources.roots.first().absolutePath,
            includeFiles = XLintMavenInputs.resolveIncludeFiles(basedir, includeFiles),
            classpath = XLintMavenInputs.collectClasspath(mavenProject),
            jdkHome = (javaHome ?: File(System.getProperty("java.home"))).absolutePath,
            languageVersion = languageVersion?.takeIf { it.isNotBlank() } ?: "2.3",
            apiVersion = apiVersion?.takeIf { it.isNotBlank() } ?: "2.3",
            jvmTarget = XLintMavenInputs.defaultJvmTarget(mavenProject, session, jvmTarget),
            kotlinStdLibPath = kotlinStdLibPath?.let { resolveAgainst(basedir, it).absolutePath },
            resultOutPath = resultDir.absolutePath,
            resultOutPrefix = "xlint",
            resultFormats = formats,
            consoleReport = consoleReport ?: true,
            severityLevel = severityLevel?.takeIf { it.isNotBlank() } ?: "SUGGESTION",
            confidenceLevel = confidenceLevel?.takeIf { it.isNotBlank() } ?: "LOW",
            enabledProcessors = enabledProcessors,
            disabledProcessors = disabledProcessors,
            overlayCacheDir = overlayCacheDir?.let { resolveAgainst(basedir, it).absolutePath },
            extendRulePath = extendRulePath?.let { resolveAgainst(basedir, it).absolutePath },
            stubJars = resolvedStubJars.keys.sorted(),
        )
        val configFile = File(mavenProject.build.directory, "xlint-run.json")
        XLintRunConfigIO.write(config, configFile.toPath())
        log.info("XLint run config written to ${configFile.absolutePath}")

        val command = runner.buildConfigCommand(configFile)
        log.info("Launching XLint runner: ${command.joinToString(" ")}")
        runner.execute(
            command = command,
            workDir = basedir,
            log = log,
            logPrefix = "xlint",
            environment = mapOf(XLintMavenRunner.RUN_CONFIG_ENV to configFile.absolutePath),
        )
        log.info("XLint report written under ${resultDir.absolutePath}")
    }
}
