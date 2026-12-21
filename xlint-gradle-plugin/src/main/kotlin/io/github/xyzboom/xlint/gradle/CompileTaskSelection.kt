package io.github.xyzboom.xlint.gradle

import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.file.SourceDirectorySet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.compile.JavaCompile
import java.io.File

internal data class AndroidVariantCompileTask(
    val variantName: String,
    val debuggable: Boolean,
    val task: JavaCompile,
)

/**
 * Captures the JavaCompile task attached to each Android variant through the
 * Android Gradle Plugin variant API. Reflection keeps this plugin free of AGP
 * compile-time dependencies.
 */
internal object AndroidVariantCompileTasks {
    private const val EXTRA_KEY = "io.github.xyzboom.xlint.androidVariantCompileTasks"

    fun register(project: Project) {
        val components = project.extensions.findByName("androidComponents") ?: return
        if (project.extensions.extraProperties.has(EXTRA_KEY)) return
        val tasks = LinkedHashMap<String, AndroidVariantCompileTask>()
        project.extensions.extraProperties.set(EXTRA_KEY, tasks)
        try {
            val selector = components.javaClass.methods
                .firstOrNull { it.name == "selector" && it.parameterCount == 0 }
                ?.invoke(components)
                ?: return
            val onVariants = components.javaClass.methods.firstOrNull {
                it.name == "onVariants" &&
                    it.parameterCount == 2 &&
                    Action::class.java.isAssignableFrom(it.parameterTypes[1])
            } ?: return
            val action = Action<Any> { variant ->
                captureVariant(variant, tasks)
            }
            onVariants.invoke(components, selector, action)
            // AGP invokes configureJavaCompileTask callbacks lazily when the
            // JavaCompile task is realized. Realize the compile tasks after
            // evaluation so selection sees the build tool's variant tasks
            // before task graph calculation instead of relying on task names.
            project.afterEvaluate {
                try {
                    project.tasks.withType(JavaCompile::class.java).forEach { }
                } catch (_: Throwable) {
                    // Ignore and keep whatever variants were already captured.
                }
            }
        } catch (_: Throwable) {
            // Projects without an AGP variant model simply fall back to the
            // source-set based selection below.
        }
    }

    private fun captureVariant(
        variant: Any,
        tasks: MutableMap<String, AndroidVariantCompileTask>,
    ) {
        try {
            val name = variant.javaClass.methods
                .firstOrNull { it.name == "getName" && it.parameterCount == 0 }
                ?.invoke(variant) as? String
                ?: return
            val debuggable = variant.javaClass.methods
                .firstOrNull { it.name == "getDebuggable" && it.parameterCount == 0 }
                ?.invoke(variant) as? Boolean
                ?: false
            val configure = variant.javaClass.methods.firstOrNull {
                it.name == "configureJavaCompileTask" && it.parameterCount == 1
            } ?: return
            val callback = object : kotlin.jvm.functions.Function1<Any, Unit> {
                override fun invoke(task: Any) {
                    if (task is JavaCompile) {
                        tasks[name] = AndroidVariantCompileTask(name, debuggable, task)
                    }
                }
            }
            configure.invoke(variant, callback)
        } catch (_: Throwable) {
            // Ignore variants whose compile task cannot be exposed.
        }
    }

    fun tasks(project: Project): List<AndroidVariantCompileTask> {
        val map = project.extensions.extraProperties.properties[EXTRA_KEY] as? Map<*, *>
            ?: return emptyList()
        return map.values.filterIsInstance<AndroidVariantCompileTask>()
    }
}

/**
 * Single source of truth for selecting the JavaCompile task(s) belonging to
 * the configured Gradle source set / Android variant.
 */
internal fun selectJavaCompileTasks(
    project: Project,
    extension: XLintExtension,
): List<JavaCompile> = selectJavaCompileTasks(
    project = project,
    sourceSetName = extension.sourceSet.get(),
    variantName = extension.variant.orNull,
)

internal fun selectJavaCompileTasks(
    project: Project,
    sourceSetName: String,
    variantName: String?,
): List<JavaCompile> {
    val androidVariants = AndroidVariantCompileTasks.tasks(project)
    if (androidVariants.isNotEmpty()) {
        val selected = selectAndroidVariant(androidVariants, variantName?.trim().orEmpty())
        return listOfNotNull(selected?.task)
    }

    val sourceSets = project.extensions.findByType(SourceSetContainer::class.java)
    val sourceSet = sourceSets?.findByName(sourceSetName)
    if (sourceSet != null) {
        val hasSources = sourceSetHasSources(sourceSet)
        if (hasSources || project.subprojects.isEmpty()) {
            val taskName = sourceSet.compileJavaTaskName
            val task = project.tasks.findByName(taskName)
            return listOfNotNull(task as? JavaCompile)
        }
    }

    if (project.subprojects.isNotEmpty()) {
        return project.allprojects
            .filter { it != project }
            .flatMap { child -> selectJavaCompileTasks(child, sourceSetName, variantName) }
            .distinctBy { it.path }
    }
    return emptyList()
}

private fun selectAndroidVariant(
    variants: List<AndroidVariantCompileTask>,
    variantName: String,
): AndroidVariantCompileTask? {
    if (variantName.isNotEmpty()) {
        return variants.firstOrNull { it.variantName == variantName }
    }
    val debuggable = variants.filter { it.debuggable }
    return (debuggable.ifEmpty { variants }).minByOrNull { it.variantName }
}

private fun sourceSetHasSources(
    sourceSet: org.gradle.api.tasks.SourceSet,
): Boolean {
    if (sourceSet.java.srcDirs.any { it.exists() && it.isDirectory }) return true
    val kotlin = sourceSet.extensions.findByName("kotlin")
    return kotlin is SourceDirectorySet && kotlin.srcDirs.any { it.exists() && it.isDirectory }
}

internal fun collectMainJavaCompileSourceFiles(
    project: Project,
    sourceSetName: String = "main",
    variantName: String? = null,
): List<File> {
    return selectJavaCompileTasks(project, sourceSetName, variantName)
        .flatMap { task -> task.source.files }
        .filter { it.isFile && it.extension == "java" }
        .distinctBy { it.absolutePath }
        .sortedBy { it.absolutePath }
}
