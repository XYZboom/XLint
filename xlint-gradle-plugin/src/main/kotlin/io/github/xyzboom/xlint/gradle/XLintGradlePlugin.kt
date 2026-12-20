package io.github.xyzboom.xlint.gradle

import com.google.gson.GsonBuilder
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.file.SourceDirectorySet
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSetContainer
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Gradle entry point for XLint.
 *
 * The plugin runs XLint in a separate JVM through [JavaExec] (required by KAA,
 * because its compiler/IntelliJ classes may conflict with Gradle's classpath).
 * Instead of constructing CLI arguments, it writes a structured
 * [XLintGradleRunConfig] JSON file and launches XLint's direct core runner;
 * the runner constructs the compiler environment, analysis application and
 * reporter directly.
 */
class XLintGradlePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val extension = project.extensions.create("xlint", XLintExtension::class.java)
        extension.report.outputDir.convention(project.layout.buildDirectory.dir("reports/xlint"))
        extension.toolVersion.convention(defaultToolVersion())

        // Keep the XLint runtime (KAA/compiler/IntelliJ classes) off the
        // Gradle daemon's plugin classpath; the runner runs in a separate JVM.
        val xlintToolClasspath = project.configurations.create("xlintToolClasspath").apply {
            isCanBeConsumed = false
            isCanBeResolved = true
            attributes(org.gradle.api.Action { attrs ->
                attrs.attribute(
                    Usage.USAGE_ATTRIBUTE,
                    project.objects.named(Usage::class.java, Usage.JAVA_RUNTIME),
                )
                attrs.attribute(
                    Category.CATEGORY_ATTRIBUTE,
                    project.objects.named(Category::class.java, Category.LIBRARY),
                )
                attrs.attribute(
                    LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                    project.objects.named(LibraryElements::class.java, LibraryElements.JAR),
                )
                attrs.attribute(
                    Bundling.BUNDLING_ATTRIBUTE,
                    project.objects.named(Bundling::class.java, Bundling.EXTERNAL),
                )
            })
            defaultDependencies(org.gradle.api.Action { dependencies ->
                val runnerProject = project.rootProject.findProject(":xlint-gradle-runner")
                if (runnerProject != null) {
                    dependencies.add(project.dependencies.create(runnerProject))
                } else {
                    dependencies.add(
                        project.dependencies.create(
                            "$XLINT_RUNNER_GROUP:xlint-gradle-runner:${extension.toolVersion.get()}"
                        )
                    )
                }
            })
        }

        val analyzerSupports: List<AnalyzerSupport> = listOf(
            NullAwayGradleSupport(project, extension, xlintToolClasspath)
        )
        analyzerSupports.forEach { it.configure() }

        val xlintCheck = project.tasks.register(
            "xlintCheck",
            JavaExec::class.java,
            org.gradle.api.Action { task: JavaExec ->
                task.group = "verification"
                task.description = "Runs XLint analysis on the configured Gradle source set"
                task.mainClass.set(XLINT_RUNNER_MAIN_CLASS)
                task.workingDir(project.projectDir)
                task.classpath = xlintToolClasspath
                task.onlyIf { extension.enabled.get() }
                task.doFirst {
                    writeRunConfig(project, extension, task, analyzerSupports)
                }
            },
        )

        project.afterEvaluate {
            for (analyzer in extension.externalAnalyzers) {
                xlintCheck.configure(org.gradle.api.Action { task ->
                    if (analyzer.taskName.isPresent) {
                        task.dependsOn(analyzer.taskName.get())
                    }
                    task.inputs.files(analyzer.outputFiles)
                })
            }
            val analysisSourceSets = collectAnalysisSourceSets(project, extension)
            if (extension.dependsOnDependencies.get()) {
                xlintCheck.configure(org.gradle.api.Action { task ->
                    for ((owner, sourceSet) in analysisSourceSets) {
                        // Build sibling-project JARs and other classpath artifacts before analysis.
                        task.dependsOn(sourceSet.compileClasspath)
                        val runtimeClasspath = owner.configurations.findByName(
                            sourceSet.runtimeClasspathConfigurationName
                        )
                        if (runtimeClasspath != null) {
                            task.dependsOn(runtimeClasspath)
                        }
                    }
                    if (AndroidSourceSetSupport.isAndroidProject(project)) {
                        for (configuration in AndroidSourceSetSupport.analysisConfigurations(project)) {
                            task.dependsOn(configuration)
                        }
                    }
                })
            }
            if (extension.dependsOnCompile.get()) {
                xlintCheck.configure(org.gradle.api.Action { task ->
                    if (AndroidSourceSetSupport.isAndroidProject(project)) {
                        val taskNames = project.tasks.names
                        val variants = LinkedHashSet<String>()
                        for (name in taskNames) {
                            if (!name.startsWith("compile")) continue
                            val suffix = when {
                                name.endsWith("DebugKotlin") -> "DebugKotlin"
                                name.endsWith("DebugJavaWithJavac") -> "DebugJavaWithJavac"
                                else -> continue
                            }
                            val variant = name.removePrefix("compile").removeSuffix(suffix)
                            if (variant.contains("UnitTest") || variant.contains("AndroidTest")) continue
                            variants.add(variant)
                        }
                        val chosen = variants.firstOrNull { it.contains("Default") }
                            ?: variants.firstOrNull { it.isEmpty() }
                            ?: variants.sorted().firstOrNull()
                        if (chosen != null) {
                            val wanted = listOf(
                                "compile${chosen}DebugJavaWithJavac",
                                "compile${chosen}DebugKotlin",
                                "dataBindingGenBaseClasses${chosen}Debug",
                                "generate${chosen}DebugRFile",
                            ).filter { it in taskNames }
                            if (wanted.isNotEmpty()) {
                                task.dependsOn(wanted.map { project.tasks.named(it) })
                            }
                        }
                    } else {
                        for ((owner, sourceSet) in analysisSourceSets) {
                            task.dependsOn(owner.tasks.named(sourceSet.classesTaskName))
                        }
                    }
                })
            }
            analyzerSupports.forEach { it.applyTaskDependencies(xlintCheck) }
        }
    }

    private fun writeRunConfig(
        project: Project,
        extension: XLintExtension,
        task: JavaExec,
        analyzerSupports: List<AnalyzerSupport>,
    ) {
        val inputs = collectAnalysisInputs(project, extension)
        if (inputs.sourceDirs.isEmpty()) {
            throw GradleException(
                "No existing source directories found for source set '${extension.sourceSet.get()}'"
            )
        }
        val sourceDirs = inputs.sourceDirs
        val sourceRoot = commonAncestor(sourceDirs)
        val hasJava = containsSourceWithExtension(sourceDirs, ".java")
        val hasKotlin = containsSourceWithExtension(sourceDirs, ".kt") || !hasJava
        val majorLanguage = if (hasKotlin) "kotlin" else "java"
        val reportFormats = extension.report.selectedFormats()
        val reportDir = extension.report.outputDir.get().asFile
        if (reportFormats.isNotEmpty()) {
            reportDir.mkdirs()
        }

        val classpath = inputs.classpath
            .filter { it.exists() }
            .map { it.absolutePath }
            .distinct()

        val includeFiles = extension.includeFiles.get().map { raw ->
            val path = Path.of(raw)
            val resolved = if (path.isAbsolute) path else project.projectDir.toPath().resolve(path)
            val normalized = resolved.toAbsolutePath().normalize()
            if (!Files.isRegularFile(normalized)) {
                throw GradleException(
                    "Included file does not exist or is not a regular file: $raw (resolved to $normalized)"
                )
            }
            normalized.toString()
        }

        val config = XLintGradleRunConfig(
            sourcePaths = sourceDirs.map { it.absolutePath },
            sourcePathPrefix = sourceRoot.absolutePath,
            majorLang = majorLanguage,
            withLang = if (hasKotlin && hasJava) "java" else null,
            sourcePath = sourceDirs.first().absolutePath,
            includeFiles = includeFiles,
            classpath = classpath,
            jdkHome = extension.jdkHome.orNull,
            languageVersion = extension.kotlinVersion.get(),
            apiVersion = extension.apiVersion.get(),
            jvmTarget = extension.jvmTarget.get(),
            kotlinStdLibPath = null,
            resultOutPath = reportDir.absolutePath,
            resultOutPrefix = "",
            resultFormats = reportFormats,
            consoleReport = extension.report.console.get(),
            severityLevel = extension.severityLevel.get(),
            confidenceLevel = extension.confidenceLevel.get(),
            extendRulePath = null,
            nullability = buildNullabilityConfig(extension, analyzerSupports),
        )

        val configFile = project.layout.buildDirectory.file("xlint/xlint-run.json").get().asFile
        configFile.parentFile.mkdirs()
        configFile.writeText(
            GsonBuilder().setPrettyPrinting().create().toJson(config)
        )
        task.environment("XLINT_RUN_CONFIG", configFile.absolutePath)
    }

    private fun buildNullabilityConfig(
        extension: XLintExtension,
        analyzerSupports: List<AnalyzerSupport>,
    ): XLintGradleNullabilityConfig {
        var defaultId = extension.nullabilityBackend.get().trim().ifEmpty { "default" }
        val defaultOptions = LinkedHashMap<String, String>()
        val scopedIds = LinkedHashMap<String, String>()

        for ((rawScope, rawId) in extension.nullabilityBackends.get()) {
            val scope = rawScope.trim()
            val id = rawId.trim()
            if (scope.isEmpty()) {
                throw GradleException("Nullability backend scope must not be empty")
            }
            if (id.isEmpty()) {
                throw GradleException("Nullability backend id for scope '$scope' must not be empty")
            }
            scopedIds[scope] = id
        }

        val scopedOptions = LinkedHashMap<String, MutableMap<String, String>>()
        for ((rawKey, value) in extension.nullabilityBackendOptions.get()) {
            val keyWithScope = rawKey.trim()
            if (keyWithScope.isEmpty()) {
                throw GradleException("Nullability backend option key must not be empty")
            }
            val colon = keyWithScope.indexOf(':')
            if (colon > 0) {
                val scope = keyWithScope.substring(0, colon).trim()
                val key = keyWithScope.substring(colon + 1).trim()
                if (key.isEmpty()) {
                    throw GradleException(
                        "Invalid nullability backend option '$rawKey': option key is empty"
                    )
                }
                if (scope !in scopedIds) {
                    throw GradleException(
                        "Nullability backend options were provided for scope '$scope' " +
                            "but no backend was configured for that scope"
                    )
                }
                scopedOptions.getOrPut(scope) { LinkedHashMap() }[key] = value
            } else {
                defaultOptions[keyWithScope] = value
            }
        }

        for (analyzer in extension.externalAnalyzers) {
            val backendId = analyzer.backendId.orNull?.trim()
            val scope = analyzer.scope.orNull?.trim()?.takeIf { it.isNotEmpty() }
            val rawOptions = analyzer.backendOptions.get()
            if (backendId.isNullOrEmpty()) {
                if (rawOptions.isNotEmpty()) {
                    throw GradleException(
                        "External analyzer '${analyzer.name}' defines backendOptions " +
                            "but no backendId"
                    )
                }
                continue
            }
            val outputPaths = analyzer.outputFiles.files
                .filter { it.exists() }
                .sortedBy { it.absolutePath }
                .map { it.absolutePath }
            val firstOutput = outputPaths.firstOrNull().orEmpty()
            val allOutputs = outputPaths.joinToString(File.pathSeparator)
            val options = LinkedHashMap<String, String>()
            for ((rawKey, rawValue) in rawOptions) {
                var key = rawKey.trim()
                if (key.isEmpty()) {
                    throw GradleException(
                        "External analyzer '${analyzer.name}' has an empty backend option key"
                    )
                }
                if (scope != null && key.startsWith("$scope:")) {
                    key = key.substring(scope.length + 1).trim()
                    if (key.isEmpty()) {
                        throw GradleException(
                            "External analyzer '${analyzer.name}' has an empty backend option key"
                        )
                    }
                }
                options[key] = rawValue
                    .replace("{output}", firstOutput)
                    .replace("{outputs}", allOutputs)
            }
            if (scope != null) {
                val existing = scopedIds[scope]
                if (existing != null && existing != backendId) {
                    throw GradleException(
                        "Nullability backend for scope '$scope' is already '$existing'; " +
                            "external analyzer '${analyzer.name}' requested '$backendId'"
                    )
                }
                scopedIds[scope] = backendId
                scopedOptions.getOrPut(scope) { LinkedHashMap() }.putAll(options)
            } else {
                if (defaultId != "default" && defaultId != backendId) {
                    throw GradleException(
                        "Global nullability backend is already '$defaultId'; " +
                            "external analyzer '${analyzer.name}' requested '$backendId'"
                    )
                }
                defaultId = backendId
                defaultOptions.putAll(options)
            }
        }

        analyzerSupports.forEach { it.applyScopeFallback(scopedIds, scopedOptions) }
        analyzerSupports.forEach { it.enrichBackendOptions(defaultId, defaultOptions) }
        for ((scope, id) in scopedIds) {
            val options = scopedOptions.getOrPut(scope) { LinkedHashMap() }
            analyzerSupports.forEach { it.enrichBackendOptions(id, options) }
        }

        return XLintGradleNullabilityConfig(
            defaultBackend = XLintGradleBackendSpec(defaultId, defaultOptions),
            scopedBackends = scopedIds.mapValues { (scope, id) ->
                XLintGradleBackendSpec(id, scopedOptions[scope].orEmpty())
            },
        )
    }

    private data class AnalysisInputs(
        val sourceDirs: List<File>,
        val classpath: List<File>,
    )

    private fun collectAnalysisSourceSets(
        project: Project,
        extension: XLintExtension,
    ): List<Pair<Project, org.gradle.api.tasks.SourceSet>> {
        if (AndroidSourceSetSupport.isAndroidProject(project)) {
            return emptyList()
        }
        val sourceSetName = extension.sourceSet.get()
        val sourceSets = project.extensions.findByType(SourceSetContainer::class.java)
        if (sourceSets != null) {
            val sourceSet = sourceSets.findByName(sourceSetName)
                ?: throw GradleException("Unknown XLint source set '$sourceSetName'")
            if (collectSourceDirs(project, sourceSet).isNotEmpty() || project.subprojects.isEmpty()) {
                return listOf(project to sourceSet)
            }
        }

        // Multi-project root application: aggregate the selected source set
        // from all subprojects. Also covers a root that applies a JVM plugin
        // but has no source directories of its own.
        val result = ArrayList<Pair<Project, org.gradle.api.tasks.SourceSet>>()
        for (subproject in project.allprojects) {
            if (subproject == project) continue
            val subSourceSets = subproject.extensions.findByType(SourceSetContainer::class.java)
                ?: continue
            val sourceSet = subSourceSets.findByName(sourceSetName) ?: continue
            result.add(subproject to sourceSet)
        }
        return result
    }

    private fun collectAnalysisInputs(
        project: Project,
        extension: XLintExtension,
    ): AnalysisInputs {
        if (AndroidSourceSetSupport.isAndroidProject(project)) {
            val aarOutDir = project.layout.buildDirectory.file("xlint/aar-classes").get().asFile
            val androidInputs = AndroidSourceSetSupport.collectInputs(
                project,
                extension.sourceSet.get(),
                aarOutDir,
            )
            if (androidInputs != null && androidInputs.sourceDirs.isNotEmpty()) {
                return AnalysisInputs(androidInputs.sourceDirs, androidInputs.classpath)
            }
        }
        val sourceSets = collectAnalysisSourceSets(project, extension)
        val sourceDirs = LinkedHashSet<File>()
        val classpath = LinkedHashSet<File>()
        for ((owner, sourceSet) in sourceSets) {
            sourceDirs.addAll(collectSourceDirs(owner, sourceSet))
            classpath.addAll(sourceSet.compileClasspath.files)
            classpath.addAll(sourceSet.runtimeClasspath.files)
            classpath.addAll(sourceSet.output.classesDirs.files)
        }
        return AnalysisInputs(sourceDirs.toList(), classpath.toList())
    }

    private fun collectSourceDirs(project: Project, sourceSet: org.gradle.api.tasks.SourceSet): List<File> {
        val dirs = LinkedHashSet<File>()
        sourceSet.java.srcDirs.filter { it.exists() && it.isDirectory }.forEach(dirs::add)
        collectKotlinSourceDirs(project, sourceSet).forEach(dirs::add)
        return dirs.toList()
    }

    private fun collectKotlinSourceDirs(
        project: Project,
        sourceSet: org.gradle.api.tasks.SourceSet,
    ): List<File> {
        val dirs = LinkedHashSet<File>()
        val kotlinExtension = sourceSet.extensions.findByName("kotlin")
        if (kotlinExtension is SourceDirectorySet) {
            kotlinExtension.srcDirs.filter { it.exists() && it.isDirectory }.forEach(dirs::add)
        }
        // Also support projects without the Kotlin Gradle plugin explicitly
        // attaching a `kotlin` directory set to the source set.
        val conventional = project.file("src/${sourceSet.name}/kotlin")
        if (conventional.exists() && conventional.isDirectory) {
            dirs.add(conventional)
        }
        return dirs.toList()
    }

    private fun containsSourceWithExtension(dirs: List<File>, extension: String): Boolean {
        return dirs.any { dir ->
            Files.walk(dir.toPath()).use { paths ->
                paths.anyMatch { Files.isRegularFile(it) && it.fileName.toString().endsWith(extension) }
            }
        }
    }

    private fun commonAncestor(dirs: List<File>): File {
        var common: Path = dirs.first().canonicalFile.toPath()
        for (dir in dirs.drop(1)) {
            var candidate = dir.canonicalFile.toPath()
            while (candidate != null && !common.startsWith(candidate)) {
                candidate = candidate.parent
            }
            if (candidate == null) {
                return dirs.first().canonicalFile
            }
            common = candidate
        }
        return common.toFile()
    }

    companion object {
        private const val XLINT_RUNNER_MAIN_CLASS = "com.github.tnoalex.runner.XLintRunner"
        private const val XLINT_RUNNER_GROUP = "com.github.tnoalex"

        private fun defaultToolVersion(): String {
            return XLintGradlePlugin::class.java.`package`?.implementationVersion ?: "1.0-SNAPSHOT"
        }
    }
}
