package io.github.xyzboom.xlint.gradle

import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.GradleException
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.file.SourceDirectorySet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.compile.JavaCompile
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
    private var sourceStubTask: TaskProvider<NullAwayStubTask>? = null
    private var dependencySourceTask: TaskProvider<NullAwayDependencySourcesTask>? = null

    private data class DependencyKey(
        val project: Project,
        val sourceSetName: String,
        val variantName: String?,
    )

    private data class DependencyState(
        val upstream: MutableMap<DependencyKey, List<Project>> = java.util.concurrent.ConcurrentHashMap(),
        val direct: MutableMap<DependencyKey, List<Project>> = java.util.concurrent.ConcurrentHashMap(),
        val javaSources: MutableMap<DependencyKey, Boolean> = java.util.concurrent.ConcurrentHashMap(),
    )

    private fun dependencyKey(target: Project): DependencyKey {
        val targetExtension = target.extensions.findByType(XLintExtension::class.java)
        val sourceSetName = targetExtension?.sourceSet?.orNull ?: extension.sourceSet.get()
        val variantName = if (target == project) {
            extension.variant.orNull
        } else {
            targetExtension?.variant?.orNull
        }
        return DependencyKey(target, sourceSetName, variantName)
    }

    /**
     * Dependency graph inspection touches every project's configurations. Share
     * the memoized graph across all XLint project extensions in this Gradle
     * build so a multi-module repository pays for each project at most once
     * instead of once per consumer module.
     */
    private fun dependencyState(): DependencyState {
        val extra = project.rootProject.extensions.extraProperties
        val key = "io.github.xyzboom.xlint.dependencyState"
        synchronized(extra) {
            val existing = if (extra.has(key)) extra.get(key) as? DependencyState else null
            return existing ?: DependencyState().also { extra.set(key, it) }
        }
    }
    override fun configure() {
        annotatorExtension.outputDir.convention(
            project.layout.buildDirectory.dir("nullaway-annotator")
        )
        annotatorExtension.stubFile.convention(
            annotatorExtension.outputDir.file("stub.jar")
        )
        annotatorExtension.libraryModelsStubFile.convention(
            annotatorExtension.outputDir.file("library-models-stub.jar")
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
        annotatorExtension.dependencySourceStubDir.convention(
            annotatorExtension.outputDir.dir("dependency-source-stubs")
        )
        val defaultAnnotatedClasses = project.provider {
            val dirs = LinkedHashSet<Any>()
            project.allprojects.forEach { candidate ->
                val candidateDirs = LinkedHashSet<Any>()
                val sourceSet = candidate.extensions
                    .findByType(SourceSetContainer::class.java)
                    ?.findByName(extension.sourceSet.get())
                if (sourceSet != null) {
                    val destinations = LinkedHashSet<File>()
                    destinations.addAll(sourceSet.output.classesDirs.files)
                    sourceSet.java.destinationDirectory.orNull?.asFile?.let(destinations::add)
                    val existing = destinations.filter { it.isDirectory }
                    if (existing.isNotEmpty()) {
                        candidateDirs.addAll(existing)
                    } else if (!AndroidSourceSetSupport.isAndroidProject(candidate)) {
                        // Non-Android projects may not have compiled yet when this
                        // provider is resolved; keep the declared destinations.
                        candidateDirs.addAll(destinations)
                    }
                }
                if (candidateDirs.isEmpty() && AndroidSourceSetSupport.isAndroidProject(candidate)) {
                    candidateDirs.addAll(AndroidSourceSetSupport.collectJavaClassesDirs(candidate, extension))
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
                task.annotatorOutputPath.set(project.provider { annotatorOutputRelativePath() })
                task.cacheDir.set(annotatorExtension.cacheDir)
                task.useCache.set(annotatorExtension.useCache)
                task.cacheFingerprint.set(cacheFingerprint)
                task.kotlinSkeletonJar.set(annotatorExtension.kotlinSkeletonJar)
                task.generatedSourceFiles.from(project.provider {
                    collectMainJavaCompileSourceFiles(
                        project,
                        extension.sourceSet.get(),
                        extension.variant.orNull,
                    )
                })
                task.generatedJarFiles.from(project.provider {
                    collectMainJavaCompileGeneratedJarFiles(
                        project,
                        extension.sourceSet.get(),
                        extension.variant.orNull,
                    )
                })
                task.dependsOn(kotlinSkeleton)
                task.dependsOn(project.provider {
                    selectJavaCompileTasks(project, extension)
                })
                task.onlyIf {
                    annotatorExtension.enabled.get() &&
                        !annotatorExtension.buildCommand.orNull.isNullOrBlank()
                }
                task.outputs.upToDateWhen { false }
            },
        )

        sourceStubTask = project.tasks.register(
            "nullAwayStub",
            NullAwayStubTask::class.java,
            org.gradle.api.Action { task: NullAwayStubTask ->
                task.group = "verification"
                task.description =
                    "Converts NullAwayAnnotator output into an annotated nullability stub JAR"
                task.toolClasspath.from(xlintToolClasspath)
                task.classesDirs.from(annotatorExtension.classesDirs)
                task.rootProjectDir.set(project.rootProject.layout.projectDirectory)
                task.projectPathFromRoot.set(relativePathFromRoot)
                task.workDir.set(annotatorExtension.outputDir.dir("work"))
                task.annotatorOutputPath.set(project.provider { annotatorOutputRelativePath() })
                task.outputFile.set(annotatorExtension.stubFile)
                task.cacheDir.set(annotatorExtension.cacheDir)
                task.useCache.set(annotatorExtension.useCache)
                task.cacheFingerprint.set(cacheFingerprint)
                task.onlyIf {
                    annotatorExtension.enabled.get() &&
                        !annotatorExtension.buildCommand.orNull.isNullOrBlank()
                }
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
                    "Recursively analyzes open-source dependency sources with NullAwayAnnotator and caches stub JARs"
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
                task.nullAwayVersion.set(annotatorExtension.nullAwayVersion)
                task.errorProneVersion.set(annotatorExtension.errorProneVersion)
                task.errorPronePluginVersion.set(annotatorExtension.errorPronePluginVersion)
                task.jsr305Version.set(annotatorExtension.jsr305Version)
                task.harnessJvmArgs.set(annotatorExtension.dependencyHarnessJvmArgs)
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
                task.outputDir.set(annotatorExtension.dependencySourceStubDir)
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
                    "Converts NullAway JDK/library models into an annotated nullability stub JAR"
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
                task.outputFile.set(annotatorExtension.libraryModelsStubFile)
                task.javaVersion.set(project.providers.systemProperty("java.version"))
                task.onlyIf { annotatorExtension.libraryModels.get() }
            },
        )
    }

    override fun applyTaskDependencies(task: TaskProvider<out Task>) {
        if (!extension.enabled.get()) return
        if (annotatorExtension.libraryModels.get()) {
            libraryModelsTask?.let { modelsTask -> task.configure { it.dependsOn(modelsTask) } }
        }
        if (annotatorExtension.enabled.get() && !annotatorExtension.buildCommand.orNull.isNullOrBlank()) {
            sourceStubTask?.let { stubTask -> task.configure { it.dependsOn(stubTask) } }
        }
        if (annotatorExtension.enabled.get() &&
            annotatorExtension.dependencySourceAnalysis.get() &&
            !annotatorExtension.buildCommand.orNull.isNullOrBlank()
        ) {
            dependencySourceTask?.let { dependencyTask -> task.configure { it.dependsOn(dependencyTask) } }
        }
        // Upstream sibling-module Java stubs are provided to this
        // project's nullability backend (the `libraryFiles` option). Follow
        // project dependencies transitively, including Kotlin-only bridge
        // modules, and wire all Java stub-producing tasks.
        project.gradle.projectsEvaluated {
            for (upstream in upstreamProjectDependencies()) {
                val stubTask = upstream.tasks.findByName("nullAwayStub") ?: continue
                task.configure { it.dependsOn(stubTask) }
            }
        }
    }

    private fun annotatorOutputRelativePath(): String = relativeAnnotatorOutputPath(
        projectDir = project.projectDir,
        rootProjectDir = project.rootProject.projectDir,
        outputDir = annotatorExtension.outputDir.dir("annotator").get().asFile,
    )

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
            } else {
                // Model-first fallback matching XLintGradlePlugin source discovery.
                val conventional = project.file("src/${sourceSet.name}/kotlin")
                if (conventional.isDirectory) dirs.add(conventional)
            }
        }
        if (dirs.isEmpty() && AndroidSourceSetSupport.isAndroidProject(project)) {
            val aarOutDir = project.layout.buildDirectory
                .dir("nullaway-annotator/aar-classes")
                .get().asFile
            AndroidSourceSetSupport.collectInputs(
                project,
                extension.sourceSet.get(),
                aarOutDir,
                extension.variant.orNull,
            )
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
            AndroidSourceSetSupport.collectInputs(
                project,
                extension.sourceSet.get(),
                aarOutDir,
                extension.variant.orNull,
            )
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
        val state = dependencyState()
        val key = dependencyKey(project)
        state.upstream[key]?.let { return it }
        val result = LinkedHashSet<Project>()
        val visited = HashSet<Project>()
        val queue = ArrayDeque<Project>()
        queue.add(project)
        visited.add(project)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            for (upstream in directProjectDependencies(current)) {
                if (!visited.add(upstream)) continue
                result.add(upstream)
                queue.add(upstream)
            }
        }
        result.remove(project)
        val resolved = result.filter(::hasJavaSources).sortedBy { it.path }
        state.upstream[key] = resolved
        return resolved
    }

    private fun directProjectDependencies(target: Project): List<Project> {
        val state = dependencyState()
        val key = dependencyKey(target)
        state.direct[key]?.let { return it }
        val configurations = LinkedHashSet<Configuration>()
        val sourceSetName = key.sourceSetName
        val variantName = key.variantName
        if (AndroidSourceSetSupport.isAndroidProject(target)) {
            configurations.addAll(
                AndroidSourceSetSupport.analysisConfigurations(target, variantName)
            )
        } else {
            val sourceSets = target.extensions.findByType(SourceSetContainer::class.java)
            val sourceSet = sourceSets?.findByName(sourceSetName)
            if (sourceSet != null) {
                listOf(
                    sourceSet.compileClasspathConfigurationName,
                    sourceSet.runtimeClasspathConfigurationName,
                ).mapNotNull { target.configurations.findByName(it) }
                    .forEach(configurations::add)
            }
        }
        if (configurations.isEmpty()) {
            configurations.addAll(fallbackDependencyConfigurations(target, sourceSetName))
        }
        val result = LinkedHashSet<Project>()
        for (configuration in configurations) {
            if (!configuration.isCanBeResolved) continue
            try {
                configuration.allDependencies
                    .filterIsInstance<ProjectDependency>()
                    .forEach { dependency ->
                        target.rootProject.findProject(dependency.path)?.let(result::add)
                    }
            } catch (_: Throwable) {
                // Non-resolvable/incomplete configurations are irrelevant here.
            }
        }
        val resolved = result.toList()
        state.direct[key] = resolved
        return resolved
    }

    /**
     * Modules without a Java SourceSetContainer still expose dependency
     * configurations. Only the main compile/runtime classpaths are relevant;
     * test/tooling configurations must not leak their project dependencies
     * into the upstream stub closure.
     */
    private fun fallbackDependencyConfigurations(
        target: Project,
        sourceSetName: String,
    ): List<Configuration> {
        val sourceSetSpecific = listOf(
            "${sourceSetName}CompileClasspath",
            "${sourceSetName}RuntimeClasspath",
        ).mapNotNull { target.configurations.findByName(it) }
            .filter { it.isCanBeResolved }
        if (sourceSetSpecific.isNotEmpty()) return sourceSetSpecific
        val standard = listOf("compileClasspath", "runtimeClasspath")
            .mapNotNull { target.configurations.findByName(it) }
            .filter { it.isCanBeResolved }
        if (standard.isNotEmpty()) return standard
        return target.configurations.filter { configuration ->
            configuration.isCanBeResolved &&
                isMainDependencyConfiguration(configuration.name)
        }
    }

    private fun isMainDependencyConfiguration(name: String): Boolean {
        val lower = name.lowercase()
        if (
            lower.contains("test") ||
            lower.contains("tool") ||
            lower.contains("processor") ||
            lower.contains("lint") ||
            lower.contains("detekt") ||
            lower.contains("ktlint") ||
            lower.contains("checker") ||
            lower.contains("jacoco") ||
            lower.contains("xlint")
        ) {
            return false
        }
        return lower == "compileclasspath" ||
            lower == "runtimeclasspath" ||
            lower.endsWith("compileclasspath") ||
            lower.endsWith("runtimeclasspath")
    }

    /**
     * Kotlin-only modules have no Java compile target of their own, so their
     * source annotator cannot run; they must still receive annotated stub JARs
     * from transitive Java project dependencies (including through Kotlin-only
     * bridge modules). Only projects that actually have Java sources produce a
     * stub JAR.
     */
    private fun hasJavaSources(target: Project): Boolean {
        val state = dependencyState()
        val key = dependencyKey(target)
        state.javaSources[key]?.let { return it }
        val selected = try {
            selectJavaCompileTasks(target, key.sourceSetName, key.variantName)
        } catch (t: Throwable) {
            project.logger.warn(
                "XLint: unable to inspect Java compile tasks for ${target.path}: ${t.message}"
            )
            return false
        }
        val hasExistingJava = selected.any { task ->
            task.source.files.any { it.isFile && it.extension == "java" }
        }
        val sourceSets = target.extensions.findByType(SourceSetContainer::class.java)
        val sourceSet = sourceSets?.findByName(key.sourceSetName)
        val hasJavaSourceRoot = sourceSet?.java?.srcDirs?.any { it.isDirectory } == true
        val hasJava = hasExistingJava || (selected.isNotEmpty() && hasJavaSourceRoot)
        state.javaSources[key] = hasJava
        return hasJava
    }

    private fun upstreamProjectStubFiles(): List<File> {
        return upstreamProjectDependencies().mapNotNull { upstream ->
            val upstreamExtension = upstream.extensions.findByType(XLintExtension::class.java)
                ?: return@mapNotNull null
            if (!upstreamExtension.enabled.get() || !upstreamExtension.nullAwayAnnotator.enabled.get()) {
                return@mapNotNull null
            }
            val file = upstreamExtension.nullAwayAnnotator.stubFile.get().asFile
            file.takeIf { it.isFile }
        }
    }

    override fun stubJars(): List<File> {
        val result = LinkedHashSet<File>()
        if (annotatorExtension.libraryModels.get()) {
            annotatorExtension.libraryModelsStubFile.orNull?.asFile?.takeIf { it.isFile }?.let(result::add)
        }
        if (annotatorExtension.enabled.get() &&
            !annotatorExtension.buildCommand.orNull.isNullOrBlank()
        ) {
            annotatorExtension.stubFile.orNull?.asFile?.takeIf { it.isFile }?.let(result::add)
        }
        result.addAll(upstreamProjectStubFiles())
        if (annotatorExtension.enabled.get() && annotatorExtension.dependencySourceAnalysis.get()) {
            val dir = annotatorExtension.dependencySourceStubDir.orNull?.asFile
            dir?.takeIf { it.isDirectory }?.listFiles()
                ?.filter { it.isFile && it.extension == "jar" }
                ?.sortedBy { it.absolutePath }
                ?.forEach(result::add)
        }
        result.addAll(annotatorExtension.libraryStubs.files.filter { it.isFile })
        return result.sortedBy { it.absolutePath }
    }

    companion object {
        const val BACKEND_ID = "nullaway"
        const val OPTION_FILE = "file"
        const val OPTION_JAR_INFER = "jarInfer"
        const val OPTION_JAR_INFER_CACHE = "jarInferCache"
        const val OPTION_LIBRARY_FILES = "libraryFiles"
        const val OPTION_DEPENDENCY_SOURCE_FILES = "dependencySourceFiles"
        const val OPTION_LIBRARY_MODEL_FILES = "libraryModelFiles"
        const val STUB_CONVERTER_MAIN_CLASS =
            "com.github.tnoalex.runner.NullAwayAnnotatorStubConverter"
        const val LIBRARY_MODELS_CONVERTER_MAIN_CLASS =
            "com.github.tnoalex.runner.NullAwayLibraryModelsConverter"
    }
}

internal fun relativeAnnotatorOutputPath(
    projectDir: File,
    rootProjectDir: File,
    outputDir: File,
): String {
    val rootPath = rootProjectDir.toPath().toAbsolutePath().normalize()
    val projectPath = projectDir.toPath().toAbsolutePath().normalize()
    val outputPath = outputDir.toPath().toAbsolutePath().normalize()
    if (!outputPath.startsWith(rootPath)) {
        throw GradleException(
            "XLint annotator output directory must be inside the root project directory: " +
                "$outputPath (root: $rootPath)"
        )
    }
    return projectPath.relativize(outputPath).toString().replace(File.separatorChar, '/')
}
