package io.github.xyzboom.xlint.gradle

import org.gradle.api.GradleException
import org.gradle.process.ExecOperations
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Shared NullAwayAnnotator invocation logic used by the project source
 * pipeline and dependency source pipeline.
 */
internal object NullAwayAnnotatorRunner {
    fun resolveAnnotatorJar(classpath: Collection<File>): File {
        val jars = classpath.filter { it.isFile && it.name.endsWith(".jar") }
        return jars.firstOrNull { it.name.startsWith("annotator-core") }
            ?: throw GradleException(
                "Could not resolve NullAwayAnnotator (edu.ucr.cs.riple.annotator:annotator-core); " +
                    "resolved jars: ${jars.joinToString { it.name }.ifEmpty { "<none>" }}; " +
                    "check repositories and xlint.nullAwayAnnotator.version"
            )
    }

    fun run(
        execOperations: ExecOperations,
        annotatorJar: File,
        buildCommand: String,
        rootProjectDir: File,
        workRoot: File,
        projectPathFromRoot: String,
        nullableAnnotation: String,
        initializer: String,
        suppressRemainingAnnotation: String,
        languageLevel: String,
    ) {
        workRoot.deleteRecursively()
        workRoot.mkdirs()
        copyDirectory(rootProjectDir, workRoot)

        val relativeProject = projectPathFromRoot.trim().trim('/', '\\')
        val copiedProjectDir = if (relativeProject.isEmpty()) workRoot else File(workRoot, relativeProject)
        if (!copiedProjectDir.isDirectory) {
            throw GradleException("Copied project directory does not exist: ${copiedProjectDir.absolutePath}")
        }

        // NullAwayAnnotator requires an empty output directory; paths.tsv belongs there too.
        val annotatorOutDir = File(copiedProjectDir, NullAwayAnnotateTask.ANNOTATOR_OUTPUT_DIR)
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
            annotatorJar.absolutePath,
            "-bc",
            "cd '$escapedWorkDir' && $buildCommand",
            "-d",
            annotatorOutDir.absolutePath,
            "-n",
            nullableAnnotation,
            "-cp",
            pathsFile.absolutePath,
            "-cn",
            "NULLAWAY",
            "-i",
            initializer,
            "-sre",
            suppressRemainingAnnotation,
            "-rboserr",
            "-ll",
            languageLevel,
        )
        execOperations.exec { spec ->
            spec.commandLine(commandLine)
            spec.workingDir(workRoot)
            spec.isIgnoreExitValue = false
        }
    }

    fun copyDirectory(source: File, target: File) {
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

    private val EXCLUDED_DIRECTORIES = setOf(
        ".gradle",
        ".git",
        ".kotlin",
        ".idea",
        "build",
    )
}
