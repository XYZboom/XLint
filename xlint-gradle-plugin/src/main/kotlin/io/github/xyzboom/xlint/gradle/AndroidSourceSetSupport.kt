package io.github.xyzboom.xlint.gradle

import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.tasks.SourceSetContainer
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

    fun collectJavaSourceDirs(project: Project, sourceSetName: String): List<File> {
        val result = LinkedHashSet<File>()
        val sourceSets = project.extensions.findByType(SourceSetContainer::class.java)
        sourceSets?.findByName(sourceSetName)?.allJava?.srcDirs?.forEach(result::add)
        val androidExtension = project.extensions.findByName("android")
        if (androidExtension != null) {
            val androidSourceSets = invokeNoArg(androidExtension, "getSourceSets")
            val androidSourceSet = androidSourceSets?.let { findByName(it, sourceSetName) }
            if (androidSourceSet != null) {
                collectDirSet(project, androidSourceSet, "getJava", result)
            }
        }
        result.add(project.file("src/$sourceSetName/java"))
        return result.toList()
    }

    fun hasJavaSources(project: Project, sourceSetName: String = "main"): Boolean {
        return collectJavaSourceDirs(project, sourceSetName).any { dir ->
            dir.isDirectory && dir.walkTopDown().any { it.isFile && it.name.endsWith(".java") }
        }
    }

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
        // AGP 8 exposes getBootClasspath() directly on the extension, while
        // AGP 9 moved it to android.getSdkComponents().getBootClasspath().
        filesFromValue(invokeNoArg(androidExtension, "getBootClasspath"), classpath)
        val sdkComponents = invokeNoArg(androidExtension, "getSdkComponents")
        if (sdkComponents != null) {
            filesFromValue(invokeNoArg(sdkComponents, "getBootClasspath"), classpath)
        }
        // Last-resort fallback for AGP versions where the boot classpath
        // provider is unavailable: resolve platforms/android-<compileSdk>/android.jar.
        if (classpath.none { it.name == "android.jar" }) {
            resolveAndroidJar(project)?.let(classpath::add)
        }
        // Generated R class jar is part of Android's compile model but not
        // always exposed through the resolvable compile/runtime configurations.
        val buildDir = project.layout.buildDirectory.get().asFile
        if (buildDir.isDirectory) {
            buildDir.walkTopDown().maxDepth(7)
                .filter { it.isFile && it.name == "R.jar" }
                .forEach(classpath::add)
            // Compiled classes include ViewBinding, AIDL, Dagger/Hilt, KSP/KAPT,
            // and other generated code produced by the module compilation.
            val javacRoot = File(buildDir, "intermediates/javac")
            if (javacRoot.isDirectory) {
                javacRoot.walkTopDown().maxDepth(4)
                    .filter { it.isDirectory && it.name == "classes" }
                    .forEach(classpath::add)
            }
            val kotlinClassesRoot = File(buildDir, "tmp/kotlin-classes")
            if (kotlinClassesRoot.isDirectory) {
                kotlinClassesRoot.listFiles()?.filter { it.isDirectory }?.forEach(classpath::add)
            }
            for (intermediate in listOf(
                "compile_library_classes_jar",
                "compile_app_classes_jar",
                "runtime_library_classes_jar",
                "runtime_app_classes_jar",
            )) {
                val root = File(buildDir, "intermediates/$intermediate")
                if (root.isDirectory) {
                    root.walkTopDown().maxDepth(5)
                        .filter { it.isFile && it.name == "classes.jar" }
                        .forEach(classpath::add)
                }
            }
        }
        if (classpath.none { it.name == "android.jar" }) {
            resolveAndroidJar(project)?.let(classpath::add)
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

    /**
     * Resolves the Android SDK stub jar without requiring AGP compile-time
     * classes. Used by Android source analysis fallback and by the
     * library-model converter to resolve Android/AndroidX facts.
     */
    fun resolveAndroidJar(project: Project): File? {
        val androidExtension = project.extensions.findByName("android") ?: return null
        val bootClasspath = LinkedHashSet<File>()
        filesFromValue(invokeNoArg(androidExtension, "getBootClasspath"), bootClasspath)
        val sdkComponents = invokeNoArg(androidExtension, "getSdkComponents")
        if (sdkComponents != null) {
            filesFromValue(invokeNoArg(sdkComponents, "getBootClasspath"), bootClasspath)
        }
        bootClasspath.firstOrNull { it.name == "android.jar" }?.let { return it }

        val sdkDir = LinkedHashSet<File>().also {
            if (sdkComponents != null) {
                filesFromValue(invokeNoArg(sdkComponents, "getSdkDirectory"), it)
            }
        }.firstOrNull() ?: run {
            val props = java.util.Properties()
            val localProps = project.rootProject.file("local.properties")
            if (localProps.isFile) {
                try {
                    localProps.inputStream().use { props.load(it) }
                } catch (_: Throwable) {
                }
            }
            val candidates = listOfNotNull(
                props.getProperty("sdk.dir"),
                System.getenv("ANDROID_HOME"),
                System.getenv("ANDROID_SDK_ROOT"),
            )
            candidates.asSequence()
                .map(String::trim)
                .filter { it.isNotEmpty() }
                .map { raw ->
                    val file = File(raw)
                    if (file.isAbsolute) file else project.rootProject.file(raw)
                }
                .firstOrNull { it.isDirectory }
        } ?: return null

        val compileSdkCandidates = listOf(
            invokeNoArg(androidExtension, "getCompileSdk"),
            invokeNoArg(androidExtension, "getCompileSdkPreview"),
            invokeNoArg(androidExtension, "getCompileSdkVersion"),
        )
        val numericApi = compileSdkCandidates.firstNotNullOfOrNull { value ->
            when (value) {
                is Number -> value.toInt()
                is String -> Regex("(\\d+)").find(value)?.groupValues?.get(1)?.toIntOrNull()
                else -> null
            }
        }
        val codename = compileSdkCandidates
            .filterIsInstance<String>()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.matches(Regex("\\d+(\\.\\d+)*")) }
        val platformsDir = File(sdkDir, "platforms")
        if (numericApi != null) {
            val exact = File(platformsDir, "android-$numericApi/android.jar")
            if (exact.isFile) return exact
            val matches = platformsDir.listFiles()
                ?.filter { it.isDirectory && Regex("^android-${Regex.escape(numericApi.toString())}(?:$|[.\\-])").containsMatchIn(it.name) }
                ?.map { File(it, "android.jar") }
                ?.filter { it.isFile }
                ?.sortedBy { it.parentFile?.name }
                .orEmpty()
            matches.firstOrNull()?.let { return it }
        }
        if (codename != null) {
            val exact = File(platformsDir, "android-$codename/android.jar")
            if (exact.isFile) return exact
            return platformsDir.listFiles()
                ?.filter { it.isDirectory }
                ?.firstOrNull { dir ->
                    val sourceProps = File(dir, "source.properties")
                    sourceProps.isFile && try {
                        java.util.Properties().also { p ->
                            sourceProps.inputStream().use { p.load(it) }
                        }.getProperty("AndroidVersion.CodeName")?.equals(codename, ignoreCase = true) == true
                    } catch (_: Throwable) {
                        false
                    }
                }
                ?.let { File(it, "android.jar") }
                ?.takeIf { it.isFile }
        }
        return null
    }

    /**
     * Classpath used only to resolve library-model owners (for example
     * AndroidX Fragment/AppCompat classes) from class bytes. AARs are expanded
     * to their classes.jar; only existing files are included.
     */
    fun resolveLibraryLookupClasspath(project: Project, aarOutDir: File): List<File> {
        val result = LinkedHashSet<File>()
        resolveAndroidJar(project)?.let(result::add)
        val rootPath = project.rootDir.canonicalFile.path + File.separator
        fun isExternal(file: File): Boolean = try {
            file.exists() && !file.canonicalFile.path.startsWith(rootPath)
        } catch (_: Throwable) {
            false
        }
        if (isAndroidProject(project)) {
            val configurations = analysisConfigurations(project)
            val compileConfigurations = configurations.filter {
                it.name.endsWith("CompileClasspath")
            }
            val entries = LinkedHashSet<File>()
            for (configuration in compileConfigurations.ifEmpty { configurations }) {
                try {
                    configuration.incoming.artifactView { view -> view.lenient(true) }
                        .files.files
                        .filter(::isExternal)
                        .forEach(entries::add)
                } catch (_: Throwable) {
                }
            }
            result.addAll(expandAarEntries(entries, aarOutDir))
        } else {
            val sourceSets = project.extensions.findByType(SourceSetContainer::class.java)
            try {
                sourceSets?.findByName("main")?.compileClasspath?.files
                    ?.filter(::isExternal)
                    ?.forEach(result::add)
            } catch (t: Throwable) {
                project.logger.debug(
                    "XLint: unable to resolve Java compile classpath for library models; continuing",
                    t,
                )
            }
        }
        return result.toList()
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

    private fun filesFromValue(value: Any?, out: MutableSet<File>) {
        if (value == null) return
        if (value is File) {
            if (value.exists()) out.add(value)
            return
        }
        if (value is java.nio.file.Path) {
            val file = value.toFile()
            if (file.exists()) out.add(file)
            return
        }
        if (value is Iterable<*>) {
            value.forEach { filesFromValue(it, out) }
            return
        }
        // Provider<T> / RegularFile / Directory
        var unwrapped: Any? = null
        for (name in listOf("getOrNull", "orNull", "get")) {
            val method = value.javaClass.methods.firstOrNull {
                it.name == name && it.parameterCount == 0
            } ?: continue
            try {
                unwrapped = method.invoke(value)
                break
            } catch (_: Throwable) {
            }
        }
        if (unwrapped != null) {
            if (unwrapped === value) return
            val before = out.size
            filesFromValue(unwrapped, out)
            if (out.size > before) return
        }
        val asFile = value.javaClass.methods.firstOrNull {
            it.name == "getAsFile" && it.parameterCount == 0
        }
        if (asFile != null) {
            try {
                val file = asFile.invoke(value)
                if (file is File && file.exists()) out.add(file)
            } catch (_: Throwable) {
            }
        }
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
                    val stamp = "${entry.length()}-${entry.lastModified()}"
                    val output = File(outDir, "${entry.nameWithoutExtension}-$digest-$stamp-classes.jar")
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
