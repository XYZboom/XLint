package io.github.xyzboom.xlint.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject

/**
 * Runs NullAwayAnnotator on a disposable copy of the root project and leaves
 * the annotated compiled classes in the copy for [NullAwaySnapshotTask].
 *
 * A copy is required because NullAwayAnnotator repeatedly invokes the target
 * build command and mutates Java sources in place. Running that nested build
 * against the live project would both rewrite the user's sources and contend
 * with the outer Gradle build for the project lock.
 */
abstract class NullAwayAnnotateTask : DefaultTask() {
    @get:Classpath
    abstract val annotatorClasspath: ConfigurableFileCollection

    @get:Input
    abstract val buildCommand: Property<String>

    /** Path of the plugin project relative to the root project (`""` for root). */
    @get:Input
    abstract val projectPathFromRoot: Property<String>

    @get:Input
    abstract val nullableAnnotation: Property<String>

    @get:Input
    abstract val initializer: Property<String>

    @get:Input
    abstract val suppressRemainingAnnotation: Property<String>

    @get:Input
    abstract val languageLevel: Property<String>

    @get:Internal
    abstract val rootProjectDir: DirectoryProperty

    @get:OutputDirectory
    abstract val workDir: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun annotate() {
        val command = buildCommand.orNull?.trim().orEmpty()
        if (command.isEmpty()) {
            throw GradleException(
                "xlint.nullAwayAnnotator.buildCommand must be set when NullAwayAnnotator is enabled"
            )
        }
        val jar = resolveAnnotatorJar()
        val workRoot = workDir.get().asFile
        workRoot.deleteRecursively()
        workRoot.mkdirs()
        copyDirectory(rootProjectDir.get().asFile, workRoot)

        val relativeProject = projectPathFromRoot.get().trim().trim('/', '\\')
        val copiedProjectDir = if (relativeProject.isEmpty()) workRoot else File(workRoot, relativeProject)
        if (!copiedProjectDir.isDirectory) {
            throw GradleException("Copied project directory does not exist: ${copiedProjectDir.absolutePath}")
        }

        // NullAwayAnnotator requires an empty output directory; paths.tsv belongs there too.
        val annotatorOutDir = File(copiedProjectDir, ANNOTATOR_OUTPUT_DIR)
        annotatorOutDir.deleteRecursively()
        annotatorOutDir.mkdirs()
        val nullawayConfig = File(annotatorOutDir, "nullaway.xml")
        val scannerConfig = File(annotatorOutDir, "scanner.xml")
        val pathsFile = File(annotatorOutDir, "paths.tsv")
        pathsFile.writeText("${nullawayConfig.absolutePath}\t${scannerConfig.absolutePath}\n")

        val escapedWorkDir = copiedProjectDir.absolutePath.replace("'", "'\\''")
        val commandLine = mutableListOf(
            File(System.getProperty("java.home"), "bin/java").absolutePath,
            "-jar",
            jar.absolutePath,
            "-bc",
            "cd '$escapedWorkDir' && $command",
            "-d",
            annotatorOutDir.absolutePath,
            "-n",
            nullableAnnotation.get(),
            "-cp",
            pathsFile.absolutePath,
            "-cn",
            "NULLAWAY",
            "-i",
            initializer.get(),
            "-sre",
            suppressRemainingAnnotation.get(),
            "-ll",
            languageLevel.get(),
        )
        execOperations.exec { spec ->
            spec.commandLine(commandLine)
            spec.workingDir(workRoot)
            spec.isIgnoreExitValue = false
        }
    }

    private fun resolveAnnotatorJar(): File {
        val jars = annotatorClasspath.files.filter { it.isFile && it.name.endsWith(".jar") }
        return jars.firstOrNull { it.name.startsWith("annotator-core") }
            ?: throw GradleException(
                "Could not resolve NullAwayAnnotator (edu.ucr.cs.riple.annotator:annotator-core); " +
                    "resolved jars: ${jars.joinToString { it.name }.ifEmpty { "<none>" }}; " +
                    "check repositories and xlint.nullAwayAnnotator.version"
            )
    }

    private fun copyDirectory(source: File, target: File) {
        val children = source.listFiles()
            ?: throw GradleException("Unable to list directory for project copy: ${source.absolutePath}")
        for (child in children) {
            if (child.name in EXCLUDED_DIRECTORIES) continue
            val destination = File(target, child.name)
            if (child.isDirectory) {
                destination.mkdirs()
                copyDirectory(child, destination)
            } else if (child.isFile) {
                destination.parentFile?.mkdirs()
                try {
                    Files.copy(
                        child.toPath(),
                        destination.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.COPY_ATTRIBUTES,
                    )
                } catch (e: Exception) {
                    throw GradleException(
                        "Unable to copy ${child.absolutePath} to ${destination.absolutePath}",
                        e,
                    )
                }
            }
        }
    }

    companion object {
        const val ANNOTATOR_OUTPUT_DIR = "build/nullaway-annotator/annotator"
        const val CLASS_RECORDS_FILE = "class_records.tsv"
        private val EXCLUDED_DIRECTORIES = setOf(
            ".gradle",
            ".git",
            ".kotlin",
            ".idea",
            "build",
        )
    }
}
