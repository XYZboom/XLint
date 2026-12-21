package io.github.xyzboom.xlint.maven

import org.apache.maven.execution.MavenSession
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.project.MavenProject
import java.io.File
import java.nio.file.Files
import java.util.Properties

internal data class XLintMavenSources(
    val roots: List<File>,
    val majorLanguage: String,
    val withLanguage: String?,
)

/** Collects Maven compile inputs without tying them to Maven lifecycle internals. */
internal object XLintMavenInputs {
    fun collectSourceRoots(
        project: MavenProject,
        configuredRoots: List<String>?,
        basedir: File,
    ): List<File> {
        val configured = configuredRoots?.filter { it.isNotBlank() }.orEmpty()
        if (configured.isNotEmpty()) {
            val resolved = configured.map { resolve(basedir, it).canonicalFile }.distinctBy { it.path }
            val missing = resolved.filterNot { it.isDirectory }
            if (missing.isNotEmpty()) {
                throw MojoExecutionException(
                    "Configured XLint sourceRoots do not exist: ${missing.joinToString { it.absolutePath }}"
                )
            }
            return resolved
        }
        val roots = LinkedHashSet<File>()
        project.compileSourceRoots.orEmpty()
            .map { resolve(basedir, it) }
            .filter { it.isDirectory }
            .forEach { roots += it.canonicalFile }
        // Kotlin Maven builds may not register the sibling Kotlin source root.
        // Derive it from the Maven model's configured Java source directory
        // rather than assuming a fixed repository-relative path.
        project.build.sourceDirectory?.takeIf { it.isNotBlank() }?.let { rawSourceDir ->
            val javaSourceDir = resolve(basedir, rawSourceDir)
            val kotlinDir = javaSourceDir.parentFile?.let { File(it, "kotlin") }
            if (kotlinDir != null && kotlinDir.isDirectory) {
                roots += kotlinDir.canonicalFile
            }
        }
        return roots.toList()
    }

    fun analyze(roots: List<File>): XLintMavenSources {
        val flags = roots.associateWith { root ->
            var kotlin = false
            var java = false
            Files.walk(root.toPath()).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { file ->
                    val name = file.fileName.toString()
                    if (name.endsWith(".kt")) kotlin = true
                    if (name.endsWith(".java")) java = true
                }
            }
            kotlin to java
        }
        val ordered = roots.sortedByDescending { root ->
            val rootFlags = flags.getValue(root)
            rootFlags.first || rootFlags.second
        }
        val hasKotlin = flags.values.any { it.first }
        val hasJava = flags.values.any { it.second }
        return XLintMavenSources(
            roots = ordered,
            majorLanguage = if (hasKotlin || !hasJava) "kotlin" else "java",
            withLanguage = if (hasKotlin && hasJava) "java" else null,
        )
    }

    fun collectClasspath(project: MavenProject): List<String> {
        val entries = LinkedHashSet<File>()
        project.compileClasspathElements.orEmpty().map(::File).filter { it.exists() }.forEach {
            entries += it.canonicalFile
        }
        project.runtimeClasspathElements.orEmpty().map(::File).filter { it.exists() }.forEach {
            entries += it.canonicalFile
        }
        val outputDirectory = project.build.outputDirectory?.takeIf { it.isNotBlank() }?.let(::File)
            ?.let { if (it.isAbsolute) it else project.basedir?.let { base -> File(base, it.path) } ?: it }
        if (outputDirectory != null && outputDirectory.isDirectory) {
            entries += outputDirectory.canonicalFile
        }
        return entries.map { it.absolutePath }
    }

    fun defaultJvmTarget(
        project: MavenProject,
        session: org.apache.maven.execution.MavenSession?,
        configured: String?,
    ): String = defaultJvmTarget(
        configured = configured,
        projectProperties = project.properties,
        userProperties = session?.userProperties,
        systemProperties = session?.systemProperties,
    )

    internal fun defaultJvmTarget(
        configured: String?,
        projectProperties: Properties?,
        userProperties: Properties?,
        systemProperties: Properties?,
    ): String {
        val raw = configured?.takeIf { it.isNotBlank() }
            ?: sequenceOf(
                "maven.compiler.release",
                "maven.compiler.target",
                "jdk.version",
                "java.version",
            ).firstNotNullOfOrNull { key ->
                sequenceOf(userProperties, projectProperties, systemProperties)
                    .mapNotNull { it?.getProperty(key)?.trim()?.takeIf { value -> value.isNotEmpty() } }
                    .firstOrNull()
            }
            ?: return "1.8"
        return if (raw == "8") "1.8" else raw
    }

    fun collectLibraryLookupClasspath(
        project: MavenProject,
        basedir: File,
        configured: List<File>?,
    ): List<File> {
        val result = LinkedHashMap<String, File>()
        resolveExistingFiles(basedir, configured, "XLint library-models lookup classpath")
            .forEach { result[it.absolutePath] = it }
        // Default lookup includes dependency JARs so DefaultLibraryModels can
        // resolve Guava/Android/AndroidX owners without passing the tool JAR.
        sequenceOf(project.compileClasspathElements, project.runtimeClasspathElements)
            .forEach { elements ->
                elements.orEmpty().map(::File).filter { it.isFile && it.name.endsWith(".jar") }
                    .forEach { result.putIfAbsent(it.canonicalFile.absolutePath, it.canonicalFile) }
            }
        return result.values.sortedBy { it.absolutePath }
    }

    fun resolveIncludeFiles(basedir: File, rawFiles: List<String>?): List<String> {
        return rawFiles.orEmpty().filter { it.isNotBlank() }.map { raw ->
            val file = resolve(basedir, raw).canonicalFile
            if (!file.isFile) {
                throw MojoExecutionException(
                    "Included file does not exist or is not a regular file: $raw (resolved to ${file.absolutePath})"
                )
            }
            file.absolutePath
        }
    }

    fun resolveExistingFiles(basedir: File, rawFiles: List<File>?, label: String): List<File> {
        return rawFiles.orEmpty().map { file ->
            val resolved = if (file.isAbsolute) file else resolve(basedir, file.path)
            resolved.canonicalFile
        }.also { files ->
            val missing = files.filterNot { it.isFile }
            if (missing.isNotEmpty()) {
                throw MojoExecutionException(
                    "$label files not found: ${missing.joinToString { it.absolutePath }}"
                )
            }
        }.distinctBy { it.path }
    }


    fun resolveExistingDirectories(basedir: File, rawDirs: List<File>?, label: String): List<File> {
        return rawDirs.orEmpty().map { file ->
            val resolved = resolveAgainst(basedir, file).canonicalFile
            resolved
        }.also { dirs ->
            val missing = dirs.filterNot { it.isDirectory }
            if (missing.isNotEmpty()) {
                throw MojoExecutionException(
                    "$label directories not found: ${missing.joinToString { it.absolutePath }}"
                )
            }
        }.distinctBy { it.path }
    }

    fun collectDefaultStubJars(project: MavenProject, session: MavenSession?, includeReactor: Boolean): List<File> {
        val result = LinkedHashMap<String, File>()
        val annotatorDir = File(project.build.directory, "nullaway-annotator")
        listOf("stub.jar").forEach { name ->
            File(annotatorDir, name).takeIf { it.isFile }?.let { result[it.absolutePath] = it }
        }
        val dependencyDir = File(annotatorDir, "dependency-source-stubs")
        dependencyDir.listFiles().orEmpty()
            .filter { it.isFile && it.extension == "jar" }
            .sortedBy { it.absolutePath }
            .forEach { result[it.absolutePath] = it }
        if (includeReactor && session != null) {
            val reactor = session.projects.orEmpty()
                .filter { it != project }
                .associateBy { "${it.groupId}:${it.artifactId}" }
            val dependencyCoordinates = project.artifacts.orEmpty()
                .mapNotNull { artifact -> artifact.groupId?.let { group -> artifact.artifactId?.let { "$group:$it" } } }
                .toSet()
            for (coordinate in dependencyCoordinates) {
                val upstream = reactor[coordinate] ?: continue
                val upstreamDir = File(upstream.build.directory, "nullaway-annotator")
                File(upstreamDir, "stub.jar").takeIf { it.isFile }?.let { result[it.absolutePath] = it }
                val upstreamDependencies = File(upstreamDir, "dependency-source-stubs")
                upstreamDependencies.listFiles().orEmpty()
                    .filter { it.isFile && it.extension == "jar" }
                    .sortedBy { it.absolutePath }
                    .forEach { result[it.absolutePath] = it }
            }
        }
        return result.values.sortedBy { it.absolutePath }
    }

    private fun resolve(base: File, path: String): File =
        File(path).let { if (it.isAbsolute) it else File(base, path) }
}

internal fun resolveAgainst(base: File, file: File): File =
    if (file.isAbsolute) file else File(base, file.path)
