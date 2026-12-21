package io.github.xyzboom.xlint.gradle

import org.gradle.api.GradleException
import java.io.File

internal data class NullAwayStubPlan(
    val classDirs: List<File>,
    val classRecords: File,
)

internal object NullAwayStubPlanner {
    fun plan(
        classesDirs: Collection<File>,
        rootProjectDir: File,
        workRoot: File,
        relativeProjectPath: String,
        annotatorOutputPath: String,
    ): NullAwayStubPlan {
        val rootPath = rootProjectDir.toPath()
        val classDirs = classesDirs.mapNotNull { dir ->
            val path = dir.toPath()
            if (path.startsWith(rootPath)) {
                val copied = File(workRoot, rootPath.relativize(path).toString())
                copied.takeIf { it.exists() }
            } else {
                dir.takeIf { it.exists() }
            }
        }.sortedBy { it.absolutePath }
        if (classDirs.isEmpty()) {
            throw GradleException(
                "No annotated class directories found for the NullAwayAnnotator stub; " +
                    "configure xlint.nullAwayAnnotator.classesDirs or check buildCommand"
            )
        }
        val relativeProject = relativeProjectPath.trim().trim('/', '\\')
        val copiedProjectDir = if (relativeProject.isEmpty()) {
            workRoot
        } else {
            File(workRoot, relativeProject)
        }
        val recordsRoot = NullAwayAnnotatorRunner.resolveAnnotatorOutputDir(
            copiedProjectDir,
            workRoot,
            annotatorOutputPath,
        )
        val classRecords = recordsRoot
            .walkTopDown()
            .filter { it.isFile && it.name == NullAwayAnnotateTask.CLASS_RECORDS_FILE }
            .maxByOrNull { it.lastModified() }
            ?: throw GradleException(
                "Could not find AnnotatorScanner class_records.tsv under " +
                    "${copiedProjectDir.absolutePath}; check xlint.nullAwayAnnotator.buildCommand " +
                    "and AnnotatorScanner configuration"
            )
        return NullAwayStubPlan(classDirs, classRecords)
    }
}
