package io.github.xyzboom.xlint.gradle

import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.artifacts.Configuration
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import java.io.File

/**
 * NullAwayAnnotator-specific Gradle integration kept outside the generic
 * XLint plugin task/config logic. Other build-driven analyzers can follow the
 * same pattern without adding analyzer branches to [XLintGradlePlugin].
 */
internal class NullAwayGradleSupport(
    private val project: Project,
    private val extension: XLintExtension,
    private val xlintToolClasspath: Configuration,
) : AnalyzerSupport {
    private val annotatorExtension get() = extension.nullAwayAnnotator
    private var libraryModelsTask: TaskProvider<NullAwayLibraryModelsTask>? = null
    private var sourceSnapshotTask: TaskProvider<NullAwaySnapshotTask>? = null

    override fun configure() {
        annotatorExtension.outputDir.convention(
            project.layout.buildDirectory.dir("nullaway-annotator")
        )
        annotatorExtension.snapshotFile.convention(
            annotatorExtension.outputDir.file("snapshot.json")
        )
        annotatorExtension.libraryModelsSnapshotFile.convention(
            annotatorExtension.outputDir.file("library-models.json")
        )
        annotatorExtension.jarInferCacheDir.convention(
            project.layout.buildDirectory.dir("nullaway-annotator/jar-infer-cache")
        )
        val defaultAnnotatedClasses = project.provider {
            val dirs = LinkedHashSet<Any>()
            project.allprojects.forEach { candidate ->
                val candidateDirs = LinkedHashSet<Any>()
                val classesDirs = candidate.extensions
                    .findByType(SourceSetContainer::class.java)
                    ?.findByName("main")
                    ?.output
                    ?.classesDirs
                    ?.files
                    .orEmpty()
                val javaDirs = classesDirs.filter { it.invariantSeparatorsPath.contains("/classes/java/") }
                (javaDirs.ifEmpty { classesDirs }).forEach(candidateDirs::add)
                if (candidateDirs.isEmpty() && AndroidSourceSetSupport.isAndroidProject(candidate)) {
                    candidateDirs.addAll(AndroidSourceSetSupport.collectJavaClassesDirs(candidate))
                }
                dirs.addAll(candidateDirs)
            }
            dirs.toList()
        }
        annotatorExtension.classesDirs.from(defaultAnnotatedClasses)

        val nullAwayAnnotatorClasspath = project.configurations.create("xlintNullAwayAnnotator").apply {
            isCanBeConsumed = false
            isCanBeResolved = true
            isTransitive = false
            defaultDependencies(org.gradle.api.Action { dependencies ->
                dependencies.add(
                    project.dependencies.create(
                        "edu.ucr.cs.riple.annotator:annotator-core:" +
                            annotatorExtension.version.get()
                    )
                )
            })
        }

        val relativePathFromRoot = project.rootProject.projectDir.toPath()
            .relativize(project.projectDir.toPath())
            .toString()
            .replace(File.separatorChar, '/')

        val nullAwayAnnotate = project.tasks.register(
            "nullAwayAnnotate",
            NullAwayAnnotateTask::class.java,
            org.gradle.api.Action { task: NullAwayAnnotateTask ->
                task.group = "verification"
                task.description = "Runs Gradle-only NullAwayAnnotator on a disposable project copy"
                task.annotatorClasspath.from(nullAwayAnnotatorClasspath)
                task.buildCommand.set(annotatorExtension.buildCommand)
                task.projectPathFromRoot.set(relativePathFromRoot)
                task.nullableAnnotation.set(annotatorExtension.nullableAnnotation)
                task.initializer.set(annotatorExtension.initializer)
                task.suppressRemainingAnnotation.set(annotatorExtension.suppressRemainingAnnotation)
                task.languageLevel.set(annotatorExtension.languageLevel)
                task.rootProjectDir.set(project.rootProject.layout.projectDirectory)
                task.workDir.set(annotatorExtension.outputDir.dir("work"))
                task.onlyIf { annotatorExtension.enabled.get() }
                task.outputs.upToDateWhen { false }
            },
        )

        sourceSnapshotTask = project.tasks.register(
            "nullAwaySnapshot",
            NullAwaySnapshotTask::class.java,
            org.gradle.api.Action { task: NullAwaySnapshotTask ->
                task.group = "verification"
                task.description =
                    "Converts NullAwayAnnotator output into an XAP nullability snapshot"
                task.toolClasspath.from(xlintToolClasspath)
                task.classesDirs.from(annotatorExtension.classesDirs)
                task.rootProjectDir.set(project.rootProject.layout.projectDirectory)
                task.projectPathFromRoot.set(relativePathFromRoot)
                task.workDir.set(annotatorExtension.outputDir.dir("work"))
                task.outputFile.set(annotatorExtension.snapshotFile)
                task.onlyIf { annotatorExtension.enabled.get() }
                task.dependsOn(nullAwayAnnotate)
            },
        )

        libraryModelsTask = project.tasks.register(
            "nullAwayLibraryModels",
            NullAwayLibraryModelsTask::class.java,
            org.gradle.api.Action { task: NullAwayLibraryModelsTask ->
                task.group = "verification"
                task.description =
                    "Converts NullAway JDK/library models into an XAP nullability snapshot"
                task.toolClasspath.from(xlintToolClasspath)
                task.outputFile.set(annotatorExtension.libraryModelsSnapshotFile)
                task.javaVersion.set(project.providers.systemProperty("java.version"))
                task.onlyIf { annotatorExtension.libraryModels.get() }
            },
        )
    }

    override fun applyTaskDependencies(task: TaskProvider<out Task>) {
        if (!extension.enabled.get() || !usesNullAwayBackend()) return
        if (annotatorExtension.libraryModels.get()) {
            libraryModelsTask?.let { modelsTask -> task.configure { it.dependsOn(modelsTask) } }
        }
        if (annotatorExtension.enabled.get() && !annotatorExtension.buildCommand.orNull.isNullOrBlank()) {
            sourceSnapshotTask?.let { snapshotTask -> task.configure { it.dependsOn(snapshotTask) } }
        }
    }

    private fun usesNullAwayBackend(): Boolean {
        if (extension.nullabilityBackend.get().trim() == BACKEND_ID) return true
        if (extension.nullabilityBackends.get().values.any { it.trim() == BACKEND_ID }) return true
        return extension.externalAnalyzers.any { it.backendId.orNull?.trim() == BACKEND_ID }
    }

    override fun enrichBackendOptions(backendId: String, options: MutableMap<String, String>) {
        if (backendId != BACKEND_ID) return
        if (annotatorExtension.enabled.get() &&
            !annotatorExtension.buildCommand.orNull.isNullOrBlank() &&
            !options.containsKey(OPTION_FILE)
        ) {
            val sourceSnapshotFile = annotatorExtension.snapshotFile.get().asFile
            if (sourceSnapshotFile.isFile) {
                options[OPTION_FILE] = sourceSnapshotFile.absolutePath
            }
        }
        if (!options.containsKey(OPTION_JAR_INFER)) {
            options[OPTION_JAR_INFER] = annotatorExtension.jarInfer.get().toString()
        }
        if (!options.containsKey(OPTION_JAR_INFER_CACHE)) {
            options[OPTION_JAR_INFER_CACHE] = annotatorExtension.jarInferCacheDir
                .get().asFile.absolutePath
        }
        val libraryFiles = annotatorExtension.librarySnapshots.files
            .filter { it.exists() }
            .sortedBy { it.absolutePath }
        if (libraryFiles.isNotEmpty() && !options.containsKey(OPTION_LIBRARY_FILES)) {
            options[OPTION_LIBRARY_FILES] = libraryFiles.joinToString(File.pathSeparator) {
                it.absolutePath
            }
        }
        if (annotatorExtension.libraryModels.get()) {
            val libraryModelsFile = annotatorExtension.libraryModelsSnapshotFile.get().asFile
            if (libraryModelsFile.isFile && !options.containsKey(OPTION_LIBRARY_MODEL_FILES)) {
                options[OPTION_LIBRARY_MODEL_FILES] = libraryModelsFile.absolutePath
            }
        }
    }

    override fun applyScopeFallback(
        scopedIds: MutableMap<String, String>,
        scopedOptions: MutableMap<String, MutableMap<String, String>>,
    ) {
        if (scopedIds["source"] == BACKEND_ID && !scopedIds.containsKey("jar")) {
            scopedIds["jar"] = BACKEND_ID
            scopedOptions["jar"] = LinkedHashMap(scopedOptions["source"].orEmpty())
        }
    }

    companion object {
        const val BACKEND_ID = "nullaway"
        const val OPTION_FILE = "file"
        const val OPTION_JAR_INFER = "jarInfer"
        const val OPTION_JAR_INFER_CACHE = "jarInferCache"
        const val OPTION_LIBRARY_FILES = "libraryFiles"
        const val OPTION_LIBRARY_MODEL_FILES = "libraryModelFiles"
        const val SNAPSHOT_CONVERTER_MAIN_CLASS =
            "com.github.tnoalex.runner.NullAwayAnnotatorSnapshotConverter"
        const val LIBRARY_MODELS_CONVERTER_MAIN_CLASS =
            "com.github.tnoalex.runner.NullAwayLibraryModelsConverter"
    }
}
