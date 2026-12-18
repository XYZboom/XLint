package io.github.xyzboom.xlint.gradle

import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import java.io.File
import java.util.zip.ZipFile

/**
 * Reflection-based Android Gradle Plugin support, kept free of AGP compile
 * dependencies so the plugin can be applied to projects without AGP on the
 * plugin classpath.
 */
internal object AndroidSourceSetSupport {
    data class AndroidInputs(
        val sourceDirs: List<File>,
        val classpath: List<File>,
        val configurations: List<Configuration>,
    )

    fun isAndroidProject(project: Project): Boolean =
        project.extensions.findByName("android") != null

    fun analysisConfigurations(project: Project): List<Configuration> {
        val candidates = try {
            project.configurations.filter { configuration ->
                configuration.isCanBeResolved &&
                    (configuration.name.endsWith("CompileClasspath") ||
                        configuration.name.endsWith("RuntimeClasspath")) &&
                    !configuration.name.contains("test", ignoreCase = true)
            }
        } catch (_: Throwable) {
            emptyList()
        }
        // Prefer the default debug variant when available; otherwise retain all
        // resolvable non-test variant configurations.
        val debug = candidates.filter { it.name.contains("debug", ignoreCase = true) }
        return (debug.ifEmpty { candidates }).distinctBy { it.name }
    }

    fun collectInputs(
        project: Project,
        sourceSetName: String,
        aarOutDir: File,
    ): AndroidInputs? {
        val androidExtension = project.extensions.findByName("android") ?: return null
        val sourceSets = invokeNoArg(androidExtension, "getSourceSets") ?: return null
        val sourceSet = findByName(sourceSets, sourceSetName) ?: return null

        val sourceDirs = LinkedHashSet<File>()
        collectDirSet(project, sourceSet, "getJava", sourceDirs)
        collectDirSet(project, sourceSet, "getKotlin", sourceDirs)
        val conventionalKotlin = project.file("src/$sourceSetName/kotlin")
        if (conventionalKotlin.isDirectory) {
            sourceDirs.add(conventionalKotlin)
        }

        val configurations = analysisConfigurations(project)
        val classpath = LinkedHashSet<File>()
        val bootClasspath = invokeNoArg(androidExtension, "getBootClasspath")
        if (bootClasspath is Iterable<*>) {
            bootClasspath.filterIsInstance<File>()
                .filter { it.exists() }
                .forEach(classpath::add)
        }
        for (configuration in configurations) {
            try {
                configuration.incoming.artifactView { view -> view.lenient(true) }
                    .files.files
                    .filter { it.exists() }
                    .forEach(classpath::add)
            } catch (_: Throwable) {
                // Keep whatever classpath entries were resolvable; KAA can
                // still analyze sources that do not need the missing artifact.
            }
        }
        return AndroidInputs(
            sourceDirs = sourceDirs.toList(),
            classpath = expandAarEntries(classpath, aarOutDir),
            configurations = configurations,
        )
    }

    fun collectJavaClassesDirs(project: Project): List<File> {
        val result = LinkedHashSet<File>()
        val root = project.layout.buildDirectory.dir("intermediates/javac").get().asFile
        if (!root.isDirectory) return emptyList()
        root.walkTopDown()
            .filter { it.isDirectory && it.name == "classes" }
            .forEach(result::add)
        return result.toList()
    }

    private fun collectDirSet(
        project: Project,
        sourceSet: Any,
        getter: String,
        out: MutableSet<File>,
    ) {
        val dirSet = invokeNoArg(sourceSet, getter) ?: return
        val dirs = invokeNoArg(dirSet, "getSrcDirs") ?: return
        if (dirs !is Iterable<*>) return
        dirs.filterIsInstance<File>()
            .filter { it.exists() && it.isDirectory }
            .forEach(out::add)
    }

    private fun findByName(container: Any, name: String): Any? {
        val method = container.javaClass.methods.firstOrNull { method ->
            method.name == "findByName" &&
                method.parameterCount == 1 &&
                method.parameterTypes[0] == String::class.java
        }
        if (method != null) {
            try {
                val found = method.invoke(container, name)
                if (found != null) return found
            } catch (_: Throwable) {
            }
        }
        if (container is Iterable<*>) {
            return container.firstOrNull { element ->
                element != null && invokeNoArg(element, "getName") == name
            }
        }
        return null
    }

    private fun invokeNoArg(target: Any, name: String): Any? {
        val method = target.javaClass.methods.firstOrNull { method ->
            method.name == name && method.parameterCount == 0
        } ?: return null
        return try {
            method.invoke(target)
        } catch (_: Throwable) {
            null
        }
    }

    private fun expandAarEntries(entries: Collection<File>, outDir: File): List<File> {
        val result = LinkedHashSet<File>()
        for (entry in entries) {
            if (!entry.extension.equals("aar", ignoreCase = true)) {
                result.add(entry)
                continue
            }
            try {
                ZipFile(entry).use { zip ->
                    val classesEntry = zip.getEntry("classes.jar") ?: return@use
                    outDir.mkdirs()
                    val digest = Integer.toHexString(entry.absolutePath.hashCode())
                    val output = File(outDir, "${entry.nameWithoutExtension}-$digest-classes.jar")
                    if (!output.exists()) {
                        zip.getInputStream(classesEntry).use { input ->
                            output.outputStream().use { outputStream ->
                                input.copyTo(outputStream)
                            }
                        }
                    }
                    result.add(output)
                }
            } catch (_: Throwable) {
                result.add(entry)
            }
        }
        return result.toList()
    }
}
