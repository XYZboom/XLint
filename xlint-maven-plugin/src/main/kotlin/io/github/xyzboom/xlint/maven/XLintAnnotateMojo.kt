package io.github.xyzboom.xlint.maven

import com.github.tnoalex.runner.XLintToolDefaults
import org.apache.maven.execution.MavenSession
import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.plugin.descriptor.PluginDescriptor
import org.apache.maven.project.MavenProject
import java.io.File

/** Runs NullAwayAnnotator on a disposable copy and emits an annotated stub JAR. */
class XLintAnnotateMojo : AbstractMojo() {
    @JvmField var project: MavenProject? = null
    @JvmField var session: MavenSession? = null
    @JvmField var plugin: PluginDescriptor? = null
    @JvmField var runnerJar: File? = null
    @JvmField var javaHome: File? = null
    @JvmField var maxHeap: String? = null
    @JvmField var skip: Boolean? = null
    @JvmField var buildCommand: String? = null
    @JvmField var annotatorJar: File? = null
    @JvmField var annotatorVersion: String? = null
    @JvmField var rootProjectDir: File? = null
    @JvmField var projectPathFromRoot: String? = null
    @JvmField var workDir: File? = null
    @JvmField var annotatorOutputDir: String? = null
    @JvmField var nullableAnnotation: String? = null
    @JvmField var initializer: String? = null
    @JvmField var suppressRemainingErrors: Boolean? = null
    @JvmField var suppressRemainingAnnotation: String? = null
    @JvmField var languageLevel: String? = null
    @JvmField var kotlinSkeletonJar: File? = null
    @JvmField var emitStub: Boolean? = null
    @JvmField var stubJar: File? = null
    @JvmField var classesDirs: List<File>? = null

    override fun execute() {
        if (skip == true) {
            log.info("Skipping XLint annotate (xlint.skip=true)")
            return
        }
        val mavenProject = project ?: throw MojoExecutionException("No Maven project injected")
        val basedir = mavenProject.basedir ?: throw MojoExecutionException("Maven project has no basedir")
        val command = buildCommand?.trim().orEmpty()
        if (command.isEmpty()) {
            throw MojoFailureException("XLint annotate requires <buildCommand>")
        }
        val runner = XLintMavenRunner(plugin, runnerJar, javaHome, maxHeap)
        val jar = resolveAnnotatorJar(basedir)
        val workRoot = workDir?.let { resolveAgainst(basedir, it) }
            ?: File(mavenProject.build.directory, "nullaway-annotator/work")
        val rootDir = rootProjectDir?.let { resolveAgainst(basedir, it) } ?: basedir
        val relativeProject = projectPathFromRoot.orEmpty().trim()
        val outputDirectory = mavenProject.build.outputDirectory
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it).let { path -> if (path.isAbsolute) path else File(basedir, path.path) } }
            ?: throw MojoExecutionException("Maven project has no build outputDirectory")
        val annotatorOutputDirValue = annotatorOutputDir?.takeIf { it.isNotBlank() }
            ?: relativeToBase(
                basedir,
                File(mavenProject.build.directory, "nullaway-annotator/annotator"),
            )
        val args = mutableListOf(
            "--annotator-jar", jar.absolutePath,
            "--build-command", command,
            "--root-project-dir", rootDir.absolutePath,
            "--work-root", workRoot.absolutePath,
            "--project-path-from-root", relativeProject,
            "--nullable-annotation", nullableAnnotation?.takeIf { it.isNotBlank() } ?: "javax.annotation.Nullable",
            "--initializer", initializer?.takeIf { it.isNotBlank() } ?: "com.uber.nullaway.annotations.Initializer",
            "--language-level", languageLevel?.takeIf { it.isNotBlank() } ?: "17",
            "--annotator-output-dir", annotatorOutputDirValue,
        )
        if (suppressRemainingErrors == true) {
            args += "--suppress-remaining-annotation"
            args += suppressRemainingAnnotation?.takeIf { it.isNotBlank() }
                ?: "org.jspecify.annotations.NullUnmarked"
        }
        kotlinSkeletonJar?.let { skeleton ->
            val resolved = resolveAgainst(basedir, skeleton)
            if (!resolved.isFile) {
                throw MojoExecutionException("XLint Kotlin skeleton JAR not found: ${resolved.absolutePath}")
            }
            args += listOf("--kotlin-skeleton-jar", resolved.absolutePath)
        }
        val commandLine = runner.buildToolCommand("com.github.tnoalex.runner.NullAwayAnnotateRunner", args)
        log.info("Running NullAwayAnnotator in disposable copy under ${workRoot.absolutePath}")
        runner.execute(commandLine, basedir, log, "xlint annotate")

        if (emitStub != false) {
            val output = stubJar?.let { resolveAgainst(basedir, it) }
                ?: File(mavenProject.build.directory, "nullaway-annotator/stub.jar")
            val resolvedClasses = if (!classesDirs.isNullOrEmpty()) {
                XLintMavenInputs.resolveExistingDirectories(basedir, classesDirs, "XLint annotated classes")
            } else {
                val copiedProject = if (relativeProject.isEmpty()) workRoot else File(workRoot, relativeProject)
                val candidate = File(
                    copiedProject,
                    relativeToBase(basedir, outputDirectory),
                )
                if (!candidate.isDirectory) {
                    throw MojoFailureException(
                        "No annotated classes directory found at ${candidate.absolutePath}; " +
                            "configure <classesDirs> or the target build command"
                    )
                }
                listOf(candidate)
            }
            XLintStubSupport.generate(runner, output, resolvedClasses, basedir, log)
        }
    }

    private fun resolveAnnotatorJar(basedir: File): File {
        annotatorJar?.let { configured ->
            val resolved = resolveAgainst(basedir, configured).canonicalFile
            if (!resolved.isFile) {
                throw MojoExecutionException("NullAwayAnnotator JAR not found: ${resolved.absolutePath}")
            }
            return resolved
        }
        val version = annotatorVersion?.takeIf { it.isNotBlank() }
            ?: XLintToolDefaults.DEFAULT_ANNOTATOR_CORE_VERSION
        val localRepository = session?.localRepository?.basedir
            ?.takeIf { it.isNotBlank() }
            ?: System.getProperty("maven.repo.local")?.takeIf { it.isNotBlank() }
        val repo = File(
            localRepository
                ?: throw MojoExecutionException(
                    "Maven local repository is unavailable; set <annotatorJar> or <annotatorVersion> with a configured repository"
                )
        )
        val candidate = File(
            repo,
            "edu/ucr/cs/riple/annotator/annotator-core/$version/annotator-core-$version.jar",
        )
        if (!candidate.isFile) {
            throw MojoExecutionException(
                "NullAwayAnnotator JAR not found at ${candidate.absolutePath}; " +
                    "install annotator-core:$version or set <annotatorJar>"
            )
        }
        return candidate
    }

    private fun relativeToBase(basedir: File, target: File): String {
        val basePath = basedir.toPath().toAbsolutePath().normalize()
        val targetPath = if (target.isAbsolute) {
            target.toPath()
        } else {
            basedir.toPath().resolve(target.path)
        }.toAbsolutePath().normalize()
        if (!targetPath.startsWith(basePath)) {
            throw MojoExecutionException(
                "XLint path must be inside the Maven project basedir: " +
                    "$targetPath (basedir: $basePath)"
            )
        }
        return basePath.relativize(targetPath).toString().replace(File.separatorChar, '/')
    }
}
