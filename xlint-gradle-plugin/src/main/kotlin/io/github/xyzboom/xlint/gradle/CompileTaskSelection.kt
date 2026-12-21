package io.github.xyzboom.xlint.gradle

import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.file.SourceDirectorySet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.compile.JavaCompile
import java.io.File

internal data class AndroidVariantCompileTask(
    val variantName: String,
    val debuggable: Boolean,
    val task: JavaCompile,
    val compileConfiguration: Configuration? = null,
    val runtimeConfiguration: Configuration? = null,
)

/**
 * Captures the JavaCompile task attached to each Android variant through the
 * Android Gradle Plugin variant API. Reflection keeps this plugin free of AGP
 * compile-time dependencies.
 */
internal object AndroidVariantCompileTasks {
    private const val EXTRA_KEY = "io.github.xyzboom.xlint.androidVariantCompileTasks"

    private val ANDROID_PLUGIN_IDS = listOf(
        "com.android.application",
        "com.android.library",
        "com.android.dynamic-feature",
        "com.android.test",
        "com.android.feature",
    )

    fun register(project: Project) {
        // XLint may be applied before AGP. Attach listeners to every project
        // in an aggregate build so Android variants are captured whenever the
        // Android plugin is eventually applied, regardless of plugin order.
        project.allprojects { candidate ->
            for (pluginId in ANDROID_PLUGIN_IDS) {
                candidate.plugins.withId(pluginId) {
                    registerForAndroid(candidate)
                }
            }
            if (candidate.extensions.findByName("androidComponents") != null) {
                registerForAndroid(candidate)
            }
        }
    }

    private fun registerForAndroid(project: Project) {
        val components = project.extensions.findByName("androidComponents") ?: return
        if (project.extensions.extraProperties.has(EXTRA_KEY)) return
        val tasks = LinkedHashMap<String, AndroidVariantCompileTask>()
        val pending = LinkedHashMap<String, PendingAndroidVariant>()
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
                captureVariant(variant, tasks, pending)
            }
            onVariants.invoke(components, selector, action)
            // AGP invokes configureJavaCompileTask callbacks lazily when the
            // JavaCompile task is realized. AGP 8.13+ no longer exposes that
            // callback on the public variant API, so fall back to the task
            // name computed by the variant API and resolve it after
            // evaluation. Realize compile tasks so configure callbacks (when
            // available) have fired before selection.
            project.afterEvaluate {
                try {
                    project.tasks.withType(JavaCompile::class.java).forEach { }
                } catch (_: Throwable) {
                    // Ignore and keep whatever variants were already captured.
                }
                for ((name, variant) in pending) {
                    if (tasks.containsKey(name)) continue
                    val task = try {
                        project.tasks.findByName(variant.taskName) as? JavaCompile
                    } catch (_: Throwable) {
                        null
                    } ?: try {
                        project.tasks.withType(JavaCompile::class.java)
                            .firstOrNull { it.name == variant.taskName }
                    } catch (_: Throwable) {
                        null
                    }
                    if (task != null) {
                        tasks[name] = AndroidVariantCompileTask(
                            variantName = name,
                            debuggable = variant.debuggable,
                            task = task,
                            compileConfiguration = variant.compileConfiguration,
                            runtimeConfiguration = variant.runtimeConfiguration,
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            // Projects without an AGP variant model simply fall back to the
            // source-set based selection below.
        }
    }

    private data class PendingAndroidVariant(
        val taskName: String,
        val debuggable: Boolean,
        val compileConfiguration: Configuration?,
        val runtimeConfiguration: Configuration?,
    )

    private fun captureVariant(
        variant: Any,
        tasks: MutableMap<String, AndroidVariantCompileTask>,
        pending: MutableMap<String, PendingAndroidVariant>,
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
            val compileConfiguration = invokeNoArg(variant, "getCompileConfiguration") as? Configuration
            val runtimeConfiguration = invokeNoArg(variant, "getRuntimeConfiguration") as? Configuration
            val taskName = computeJavaCompileTaskName(variant, name)
            pending[name] = PendingAndroidVariant(
                taskName = taskName,
                debuggable = debuggable,
                compileConfiguration = compileConfiguration,
                runtimeConfiguration = runtimeConfiguration,
            )
            val configure = variant.javaClass.methods.firstOrNull {
                it.name == "configureJavaCompileTask" && it.parameterCount == 1
            } ?: return
            val callback = Action<Any> { task ->
                if (task is JavaCompile) {
                    tasks[name] = AndroidVariantCompileTask(
                        variantName = name,
                        debuggable = debuggable,
                        task = task,
                        compileConfiguration = compileConfiguration,
                        runtimeConfiguration = runtimeConfiguration,
                    )
                }
            }
            configure.invoke(variant, callback)
        } catch (_: Throwable) {
            // Ignore variants whose compile task cannot be exposed.
        }
    }

    private fun computeJavaCompileTaskName(variant: Any, variantName: String): String {
        val computed = try {
            variant.javaClass.methods
                .firstOrNull {
                    it.name == "computeTaskName" &&
                        it.parameterCount == 2 &&
                        it.parameterTypes[0] == String::class.java &&
                        it.parameterTypes[1] == String::class.java
                }
                ?.invoke(variant, "compile", "JavaWithJavac") as? String
        } catch (_: Throwable) {
            null
        }
        if (!computed.isNullOrBlank()) return computed
        val capitalized = variantName.replaceFirstChar { it.uppercaseChar() }
        return "compile${capitalized}JavaWithJavac"
    }

    fun tasks(project: Project): List<AndroidVariantCompileTask> {
        val map = project.extensions.extraProperties.properties[EXTRA_KEY] as? Map<*, *>
            ?: return emptyList()
        return map.values.filterIsInstance<AndroidVariantCompileTask>()
    }

    private fun invokeNoArg(target: Any, methodName: String): Any? = try {
        target.javaClass.methods
            .firstOrNull { it.name == methodName && it.parameterCount == 0 }
            ?.invoke(target)
    } catch (_: Throwable) {
        null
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
        val selected = selectAndroidVariant(project, androidVariants, variantName?.trim().orEmpty())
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

internal fun selectedAndroidVariant(
    project: Project,
    variantName: String?,
): AndroidVariantCompileTask? {
    val variants = AndroidVariantCompileTasks.tasks(project)
    if (variants.isEmpty()) return null
    return selectAndroidVariant(project, variants, variantName?.trim().orEmpty())
}

internal fun selectAndroidVariant(
    project: Project,
    variants: List<AndroidVariantCompileTask>,
    variantName: String,
): AndroidVariantCompileTask? {
    val available = variants.map { it.variantName }.sorted()
    if (variantName.isNotEmpty()) {
        return variants.firstOrNull { it.variantName == variantName }
            ?: throw GradleException(
                "Unknown XLint Android variant '$variantName' for ${project.path}. " +
                    "Available variants: ${available.joinToString(", ")}"
            )
    }
    val debuggable = variants.filter { it.debuggable }
    val selected = (debuggable.ifEmpty { variants }).minByOrNull { it.variantName }
    if (debuggable.size > 1) {
        project.logger.info(
            "XLint: multiple debuggable Android variants (${debuggable.map { it.variantName }.sorted()}) " +
                "for ${project.path}; selected '${selected?.variantName}' deterministically by name. " +
                "Set xlint.variant to choose explicitly."
        )
    }
    return selected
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

/**
 * Project-local JARs on the selected JavaCompile classpath are build outputs
 * (for example AGP's generated R.jar). They must be copied into the
 * disposable project as well, otherwise the nested build would reference a
 * generated classpath entry that is absent from the copy.
 */
internal fun collectMainJavaCompileGeneratedJarFiles(
    project: Project,
    sourceSetName: String = "main",
    variantName: String? = null,
): List<File> {
    val root = project.rootProject.projectDir.toPath().toAbsolutePath().normalize()
    return selectJavaCompileTasks(project, sourceSetName, variantName)
        .flatMap { task -> task.classpath.files }
        .filter { file ->
            file.isFile &&
                (file.extension.equals("jar", ignoreCase = true) ||
                    file.extension.equals("zip", ignoreCase = true)) &&
                file.toPath().toAbsolutePath().normalize().startsWith(root)
        }
        .distinctBy { it.absolutePath }
        .sortedBy { it.absolutePath }
}
