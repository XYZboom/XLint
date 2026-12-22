package com.github.tnoalex.runner

import com.github.tnoalex.XLintCoreBundle
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Content-addressed cache for the final KAA analysis (stage D). The key uses
 * normalized content hashes and analysis configuration only - never absolute
 * paths or mtimes - so editing one Kotlin source invalidates only that input.
 */
object AnalysisCache {
    const val VERSION = "kaa-analysis-3"

    /**
     * Build identity of the XLint tool producing the final report. The outer
     * report cache must be invalidated when XLint changes; lower-level stub
     * caches deliberately do not include this fingerprint.
     */
    fun currentBuildFingerprint(): String = runCatching {
        val version = XLintCoreBundle.message("meta.XLintVersion")
        val buildTime = XLintCoreBundle.message("meta.XLintBuildTime")
        "$version|$buildTime"
    }.getOrDefault("unknown|unknown")

    fun key(
        config: XLintRunConfig,
        sourceRoots: List<Path>,
        rawClasspath: List<Path>,
        stubJars: List<Path>,
        result: StubClasspathBuilder.Result,
        xlintBuildFingerprint: String = currentBuildFingerprint(),
    ): String = buildString {
        append(VERSION).append('\n')
        append("xlintBuild=").append(xlintBuildFingerprint).append('\n')
        append("majorLang=").append(config.majorLang).append('\n')
        append("withLang=").append(config.withLang.orEmpty()).append('\n')
        append("languageVersion=").append(config.languageVersion).append('\n')
        append("apiVersion=").append(config.apiVersion).append('\n')
        append("jvmTarget=").append(config.jvmTarget).append('\n')
        append("confidence=").append(config.confidenceLevel).append('\n')
        append("severity=").append(config.severityLevel).append('\n')
        append("include=").append(config.includeFiles.sorted().joinToString(",")).append('\n')
        append("enabledProcessors=").append(config.enabledProcessors.sorted().joinToString(",")).append('\n')
        append("disabledProcessors=").append(config.disabledProcessors.sorted().joinToString(",")).append('\n')
        append("resultFormats=").append(config.resultFormats.sorted().joinToString(",")).append('\n')
        append("extendRule=").append(config.extendRulePath?.let { hashPath(Path.of(it)) }.orEmpty()).append('\n')
        append("jdk=").append(System.getProperty("java.version").orEmpty()).append('\n')
        append("sources=").append(hashSources(sourceRoots)).append('\n')
        append("classpath=").append(hashPaths(rawClasspath)).append('\n')
        append("stubJars=").append(hashPaths(stubJars)).append('\n')
        append("stubOwners=").append(result.stubOwners.sorted().joinToString(",")).append('\n')
        append("sdkStub=").append(result.sdkStubJar?.let { hashPath(it) }.orEmpty()).append('\n')
    }.let { sha256Hex(it) }

    fun defaultRoot(config: XLintRunConfig): Path {
        val base = config.overlayCacheDir?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
            ?: StubClasspathBuilder.defaultCacheDir()
        return base.resolve("kaa-analysis")
    }

    fun lookup(cacheRoot: Path, key: String): Path? {
        val entry = cacheRoot.resolve(key)
        val marker = entry.resolve("complete")
        if (!Files.isRegularFile(marker)) return null
        val resultDir = entry.resolve("result")
        if (!Files.isDirectory(resultDir)) return null
        return entry
    }

    fun restore(entry: Path, resultOutPath: Path) {
        val resultDir = entry.resolve("result")
        if (Files.isDirectory(resultDir)) {
            copyTree(resultDir, resultOutPath)
        }
    }

    fun readConsole(entry: Path): String? {
        val file = entry.resolve("console.txt")
        return if (Files.isRegularFile(file)) Files.readString(file, StandardCharsets.UTF_8) else null
    }

    fun store(cacheRoot: Path, key: String, resultOutPath: Path?, consoleText: String?) {
        val parent = cacheRoot
        Files.createDirectories(parent)
        val temp = Files.createTempDirectory(parent, ".tmp-")
        try {
            val resultDir = temp.resolve("result")
            Files.createDirectories(resultDir)
            if (resultOutPath != null && Files.isDirectory(resultOutPath)) {
                copyTree(resultOutPath, resultDir)
            }
            if (consoleText != null) {
                Files.writeString(temp.resolve("console.txt"), consoleText, StandardCharsets.UTF_8)
            }
            Files.writeString(temp.resolve("complete"), key, StandardCharsets.UTF_8)
            val target = cacheRoot.resolve(key)
            val backup = if (Files.exists(target)) {
                val old = cacheRoot.resolve(".old-${System.nanoTime()}")
                runCatching { Files.move(target, old, StandardCopyOption.ATOMIC_MOVE) }
                    .getOrElse { Files.move(target, old) }
                old
            } else null
            try {
                runCatching { Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE) }
                    .getOrElse { Files.move(temp, target) }
                backup?.let(::deleteRecursively)
            } catch (e: Exception) {
                // Another worker may have completed the same key concurrently.
                deleteRecursively(temp)
                if (Files.isRegularFile(target.resolve("complete"))) {
                    backup?.let(::deleteRecursively)
                    return
                }
                backup?.let { old -> if (!Files.exists(target)) runCatching { Files.move(old, target) } }
                throw e
            }
        } catch (e: Exception) {
            deleteRecursively(temp)
            throw e
        }
    }

    private fun hashSources(roots: List<Path>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val files = ArrayList<Pair<String, Path>>()
        for (root in roots) {
            if (!Files.exists(root)) continue
            if (Files.isRegularFile(root)) {
                files.add(root.fileName.toString() to root)
            } else {
                Files.walk(root).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.forEach { file ->
                        files.add(root.relativize(file).toString().replace('\\', '/') to file)
                    }
                }
            }
        }
        for ((name, file) in files.sortedBy { it.first }) {
            digest.update(name.toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
            digest.update(hashPath(file).toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hashPaths(paths: List<Path>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (path in paths.sortedBy { it.fileName?.toString().orEmpty() }) {
            if (!Files.exists(path)) continue
            digest.update(hashPath(path).toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hashPath(path: Path): String {
        if (Files.isRegularFile(path)) return sha256File(path)
        val digest = MessageDigest.getInstance("SHA-256")
        Files.walk(path).use { stream ->
            stream.filter { Files.isRegularFile(it) }.sorted().forEach { file ->
                val rel = path.relativize(file).toString().replace('\\', '/')
                digest.update(rel.toByteArray(StandardCharsets.UTF_8))
                digest.update(0)
                digest.update(sha256File(file).toByteArray(StandardCharsets.UTF_8))
                digest.update(0)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun copyTree(source: Path, target: Path) {
        Files.createDirectories(target)
        Files.walk(source).use { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { file ->
                val rel = source.relativize(file)
                val destination = target.resolve(rel)
                destination.parent?.let(Files::createDirectories)
                Files.copy(file, destination, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }
}
