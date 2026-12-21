package io.github.xyzboom.xlint.gradle

import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.file.SourceDirectorySet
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
    private var dependencySourceTask: TaskProvider<NullAwayDependencySourcesTask>? = null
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
        annotatorExtension.kotlinSkeletonJar.convention(
            annotatorExtension.outputDir.file("kotlin-skeleton/skeleton.jar")
        )
        annotatorExtension.jarInferCacheDir.convention(
            project.layout.buildDirectory.dir("nullaway-annotator/jar-infer-cache")
        )
        annotatorExtension.cacheDir.convention(
            project.layout.dir(project.provider { NullAwaySourceCache.defaultRoot().toFile() })
        )
        annotatorExtension.dependencySourceSnapshotDir.convention(
            annotatorExtension.outputDir.dir("dependency-sources")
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
            attributes(org.gradle.api.Action { attrs ->
                // annotator-core >= 1.3.16 publishes both external and shadowed
                // variants. The runner launches the fat jar with `java -jar`, so
                // select the shadowed runtime variant explicitly.
                attrs.attribute(
                    org.gradle.api.attributes.Bundling.BUNDLING_ATTRIBUTE,
                    project.objects.named(
                        org.gradle.api.attributes.Bundling::class.java,
                        org.gradle.api.attributes.Bundling.SHADOWED,
                    ),
                )
            })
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

        val cacheFingerprint = project.provider {
            NullAwaySourceCacheFingerprints.forProject(
                extension = annotatorExtension,
                projectPathFromRoot = relativePathFromRoot,
                annotatorClasspath = nullAwayAnnotatorClasspath.files,
                toolClasspath = xlintToolClasspath.files,
            )
        }

        val kotlinSkeleton = project.tasks.register(
            "nullAwayKotlinSkeleton",
            NullAwayKotlinSkeletonTask::class.java,
            org.gradle.api.Action { task: NullAwayKotlinSkeletonTask ->
                task.group = "verification"
                task.description =
                    "Generates a Kotlin declaration skeleton for mixed Java/NullAway analysis"
                task.toolClasspath.from(xlintToolClasspath)
                task.sourceDirs.from(project.provider { collectKotlinSkeletonSourceDirs() })
                task.compileClasspath.from(project.provider { collectKotlinSkeletonClasspath() })
                task.apiVersion.set(extension.apiVersion)
                task.languageVersion.set(extension.kotlinVersion)
                task.jvmTarget.set(extension.jvmTarget)
                task.jdkHome.set(
                    extension.jdkHome.orElse(project.providers.systemProperty("java.home"))
                )
                task.compileClasspathFingerprint.set(project.provider {
                    fingerprintFiles(collectKotlinSkeletonClasspath())
                })
                task.jdkHomeFingerprint.set(project.provider {
                    "${extension.jdkHome.orNull.orEmpty()}|${System.getProperty("java.version")}"
                })
                task.outputFile.set(annotatorExtension.kotlinSkeletonJar)
                task.onlyIf {
                    annotatorExtension.enabled.get() &&
                        annotatorExtension.kotlinSkeleton.get() &&
                        hasKotlinSources()
                }
            },
        )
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
                task.suppressRemainingErrors.set(annotatorExtension.suppressRemainingErrors)
                task.suppressRemainingAnnotation.set(annotatorExtension.suppressRemainingAnnotation)
                task.languageLevel.set(annotatorExtension.languageLevel)
                task.rootProjectDir.set(project.rootProject.layout.projectDirectory)
                task.workDir.set(annotatorExtension.outputDir.dir("work"))
                task.cacheDir.set(annotatorExtension.cacheDir)
                task.useCache.set(annotatorExtension.useCache)
                task.cacheFingerprint.set(cacheFingerprint)
                task.kotlinSkeletonJar.set(annotatorExtension.kotlinSkeletonJar)
                task.dependsOn(kotlinSkeleton)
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
                task.cacheDir.set(annotatorExtension.cacheDir)
                task.useCache.set(annotatorExtension.useCache)
                task.cacheFingerprint.set(cacheFingerprint)
                task.onlyIf { annotatorExtension.enabled.get() }
                task.dependsOn(nullAwayAnnotate)
            },
        )

        val collectedDependencies = project.provider {
            NullAwayDependencyCollector.collect(project)
        }
        dependencySourceTask = project.tasks.register(
            "nullAwayDependencySources",
            NullAwayDependencySourcesTask::class.java,
            org.gradle.api.Action { task: NullAwayDependencySourcesTask ->
                task.group = "verification"
                task.description =
                    "Recursively analyzes open-source dependency sources with NullAwayAnnotator and caches snapshots"
                task.toolClasspath.from(xlintToolClasspath)
                task.annotatorClasspath.from(nullAwayAnnotatorClasspath)
                task.compileClasspath.from(collectedDependencies.map { it.compileClasspath })
                task.sourceEntries.set(collectedDependencies.map { it.sourceEntries })
                task.binaryEntries.set(collectedDependencies.map { it.binaryEntries })
                task.dependencyClasspaths.set(collectedDependencies.map { collected ->
                    collected.dependencyClasspaths.mapValues { (_, files) ->
                        files.joinToString(File.pathSeparator) { it.absolutePath }
                    }
                })
                task.nullAwayVersion.set("0.10.10")
                task.errorProneVersion.set("2.27.0")
                task.annotatorVersion.set(annotatorExtension.version)
                task.nullableAnnotation.set(annotatorExtension.nullableAnnotation)
                task.initializer.set(annotatorExtension.initializer)
                task.suppressRemainingErrors.set(annotatorExtension.suppressRemainingErrors)
                task.suppressRemainingAnnotation.set(annotatorExtension.suppressRemainingAnnotation)
                task.languageLevel.set(annotatorExtension.languageLevel)
                task.gradleExecutable.set(project.provider { NullAwayDependencyCollector.gradleExecutable(project) })
                task.cacheDir.set(annotatorExtension.cacheDir)
                task.useCache.set(annotatorExtension.useCache)
                task.workDir.set(annotatorExtension.outputDir.dir("dependency-work"))
                task.outputDir.set(annotatorExtension.dependencySourceSnapshotDir)
                task.onlyIf {
                    annotatorExtension.enabled.get() &&
                        annotatorExtension.dependencySourceAnalysis.get() &&
                        !annotatorExtension.buildCommand.orNull.isNullOrBlank()
                }
                task.outputs.upToDateWhen { false }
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
                // DefaultLibraryModels contains Android/AndroidX/Support-library
                // entries; the converter resolves their JVM descriptors from
                // class bytes. Keep the project/SDK lookup classpath separate
                // from the converter tool classpath to avoid shadowing.
                val libraryLookupAarDir = project.layout.buildDirectory
                    .dir("nullaway-annotator/aar-classes")
                    .get().asFile
                task.lookupClasspath.from(project.provider {
                    AndroidSourceSetSupport.resolveLibraryLookupClasspath(
                        project,
                        libraryLookupAarDir,
                    )
                })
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
        if (annotatorExtension.enabled.get() &&
            annotatorExtension.dependencySourceAnalysis.get() &&
            !annotatorExtension.buildCommand.orNull.isNullOrBlank()
        ) {
            dependencySourceTask?.let { dependencyTask -> task.configure { it.dependsOn(dependencyTask) } }
        }
        // Upstream sibling-module Java snapshots are merged into this
        // project's nullability backend (the `libraryFiles` option). Wire the
        // matching snapshot tasks without introducing cycles: only direct
        // project dependencies are followed.
        project.gradle.projectsEvaluated {
            for (upstream in upstreamProjectDependencies()) {
                val snapshotTask = upstream.tasks.findByName("nullAwaySnapshot") ?: continue
                task.configure { it.dependsOn(snapshotTask) }
            }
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
        val libraryFiles = LinkedHashSet<File>()
        libraryFiles.addAll(
            annotatorExtension.librarySnapshots.files.filter { it.exists() }
        )
        libraryFiles.addAll(upstreamProjectSnapshotFiles())
        val sortedLibraryFiles = libraryFiles.sortedBy { it.absolutePath }
        if (sortedLibraryFiles.isNotEmpty() && !options.containsKey(OPTION_LIBRARY_FILES)) {
            options[OPTION_LIBRARY_FILES] = sortedLibraryFiles.joinToString(File.pathSeparator) {
                it.absolutePath
            }
        }
        if (annotatorExtension.libraryModels.get()) {
            val libraryModelsFile = annotatorExtension.libraryModelsSnapshotFile.get().asFile
            if (libraryModelsFile.isFile && !options.containsKey(OPTION_LIBRARY_MODEL_FILES)) {
                options[OPTION_LIBRARY_MODEL_FILES] = libraryModelsFile.absolutePath
            }
        }
        if (annotatorExtension.dependencySourceAnalysis.get() &&
            !options.containsKey(OPTION_DEPENDENCY_SOURCE_FILES)
        ) {
            val dependencyDir = annotatorExtension.dependencySourceSnapshotDir.get().asFile
            val dependencyFiles = dependencyDir
                .takeIf { it.isDirectory }
                ?.listFiles()
                .orEmpty()
                .filter { it.isFile && it.extension == "json" }
                .sortedBy { it.absolutePath }
            if (dependencyFiles.isNotEmpty()) {
                options[OPTION_DEPENDENCY_SOURCE_FILES] = dependencyFiles.joinToString(File.pathSeparator) {
                    it.absolutePath
                }
            }
        }
    }

    private fun collectKotlinSkeletonSourceDirs(): List<File> {
        val dirs = LinkedHashSet<File>()
        val sourceSets = project.extensions.findByType(SourceSetContainer::class.java)
        val sourceSet = sourceSets?.findByName(extension.sourceSet.get())
        if (sourceSet != null) {
            sourceSet.java.srcDirs
                .filter { it.exists() && it.isDirectory }
                .forEach(dirs::add)
            val kotlinExtension = sourceSet.extensions.findByName("kotlin")
            if (kotlinExtension is SourceDirectorySet) {
                kotlinExtension.srcDirs
                    .filter { it.exists() && it.isDirectory }
                    .forEach(dirs::add)
            }
            val conventional = project.file("src/${sourceSet.name}/kotlin")
            if (conventional.isDirectory) dirs.add(conventional)
        }
        if (dirs.isEmpty() && AndroidSourceSetSupport.isAndroidProject(project)) {
            val aarOutDir = project.layout.buildDirectory
                .dir("nullaway-annotator/aar-classes")
                .get().asFile
            AndroidSourceSetSupport.collectInputs(project, extension.sourceSet.get(), aarOutDir)
                ?.sourceDirs
                ?.filter { it.exists() && it.isDirectory }
                ?.forEach(dirs::add)
        }
        return dirs.toList()
    }

    private fun collectKotlinSkeletonClasspath(): List<File> {
        val result = LinkedHashSet<File>()
        val sourceSets = project.extensions.findByType(SourceSetContainer::class.java)
        val sourceSet = sourceSets?.findByName(extension.sourceSet.get())
        if (sourceSet != null) {
            sourceSet.compileClasspath.files
                .filter { it.exists() }
                .forEach(result::add)
            sourceSet.runtimeClasspath.files
                .filter { it.exists() }
                .forEach(result::add)
        }
        if (result.isEmpty() && AndroidSourceSetSupport.isAndroidProject(project)) {
            val aarOutDir = project.layout.buildDirectory
                .dir("nullaway-annotator/aar-classes")
                .get().asFile
            AndroidSourceSetSupport.collectInputs(project, extension.sourceSet.get(), aarOutDir)
                ?.classpath
                ?.filter { it.exists() }
                ?.forEach(result::add)
        }
        return result.toList()
    }

    private fun fingerprintFiles(files: Collection<File>): String {
        val canonical = files
            .filter { it.exists() }
            .map { "${it.absolutePath}:${it.length()}:${it.lastModified()}" }
            .sorted()
            .joinToString("\n")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun hasKotlinSources(): Boolean {
        return collectKotlinSkeletonSourceDirs().any { dir ->
            dir.walkTopDown().any { it.isFile && it.name.endsWith(".kt") }
        }
    }

    private fun upstreamProjectDependencies(): List<Project> {
        val result = LinkedHashSet<Project>()
        for (configuration in project.configurations) {
            if (configuration.name.contains("test", ignoreCase = true)) continue
            try {
                configuration.allDependencies
                    .filterIsInstance<ProjectDependency>()
                    .forEach { dependency ->
                        val upstream = project.rootProject.findProject(dependency.path)
                        if (upstream != null) result.add(upstream)
                    }
            } catch (_: Throwable) {
                // Non-resolvable/incomplete configurations are irrelevant here.
            }
        }
        result.remove(project)
        return result.filter(::hasJavaSources)
    }

    /**
     * Kotlin-only upstream modules often have no Java compile target; their
     * annotator run fails with "AnnotatorScanner is not configured", and a hard
     * task dependency would skip this module's analysis. Only merge snapshots
     * from sibling modules that actually have Java sources.
     */
    private fun hasJavaSources(project: Project): Boolean {
        val javaRoot = project.file("src/main/java")
        if (!javaRoot.isDirectory) return false
        return javaRoot.walkTopDown().any { it.isFile && it.name.endsWith(".java") }
    }

    private fun upstreamProjectSnapshotFiles(): List<File> {
        return upstreamProjectDependencies().mapNotNull { upstream ->
            val upstreamExtension = upstream.extensions.findByType(XLintExtension::class.java)
                ?: return@mapNotNull null
            if (!upstreamExtension.enabled.get() || !upstreamExtension.nullAwayAnnotator.enabled.get()) {
                return@mapNotNull null
            }
            val file = upstreamExtension.nullAwayAnnotator.snapshotFile.get().asFile
            file.takeIf { it.isFile }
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
        const val OPTION_DEPENDENCY_SOURCE_FILES = "dependencySourceFiles"
        const val OPTION_LIBRARY_MODEL_FILES = "libraryModelFiles"
        const val SNAPSHOT_CONVERTER_MAIN_CLASS =
            "com.github.tnoalex.runner.NullAwayAnnotatorSnapshotConverter"
        const val LIBRARY_MODELS_CONVERTER_MAIN_CLASS =
            "com.github.tnoalex.runner.NullAwayLibraryModelsConverter"
    }
}
