package io.github.xyzboom.xlint.gradle

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.TreeMap
import java.util.zip.ZipFile

/**
 * Persistent cache for NullAwayAnnotator snapshots stored under
 * `~/.xlint/nullaway-source-models` by default. The cache is shared by the
 * Gradle plugin's source analysis and future dependency-source analysis.
 *
 * Paths are resolved with `user.home`, never a literal `~`, so the same code
 * works on Linux, macOS and Windows.
 */
internal data class NullAwaySourceCacheIdentity(
    val cacheKey: String,
    val sourceKind: String,
    val source: String,
    val commit: String? = null,
)

internal data class NullAwaySourceCacheFingerprint(
    val protocolVersion: String,
    val nullAwayVersion: String,
    val annotatorVersion: String,
    val errorProneVersion: String,
    val jdkVersion: String,
    val configFingerprint: String,
) {
    fun canonicalString(): String = listOf(
        protocolVersion,
        nullAwayVersion,
        annotatorVersion,
        errorProneVersion,
        jdkVersion,
        configFingerprint,
    ).joinToString("\u0000")
}

internal class NullAwaySourceCache(
    val root: Path,
) {
    private val gson = GsonBuilder().setPrettyPrinting().create()

    private fun legacyEntryDir(identity: NullAwaySourceCacheIdentity): Path =
        root.resolve(sha256Hex(identity.cacheKey))

    fun entryDir(identity: NullAwaySourceCacheIdentity): Path =
        legacyEntryDir(identity)

    fun entryDir(identity: NullAwaySourceCacheIdentity, fingerprint: String): Path =
        root.resolve(sha256Hex(identity.cacheKey + "\u0000" + fingerprint))

    fun snapshotPath(identity: NullAwaySourceCacheIdentity, fingerprint: String): Path =
        entryDir(identity, fingerprint).resolve(SNAPSHOT_FILE)

    fun metadataPath(identity: NullAwaySourceCacheIdentity, fingerprint: String): Path =
        entryDir(identity, fingerprint).resolve(METADATA_FILE)

    fun lookup(
        identity: NullAwaySourceCacheIdentity,
        fingerprint: String,
    ): Path? {
        return lookupEntry(entryDir(identity, fingerprint), identity, fingerprint)
            ?: lookupEntry(legacyEntryDir(identity), identity, fingerprint)
    }

    private fun lookupEntry(
        entry: Path,
        identity: NullAwaySourceCacheIdentity,
        fingerprint: String,
    ): Path? {
        val metadataFile = entry.resolve(METADATA_FILE)
        if (!Files.isRegularFile(metadataFile)) return null
        val metadata = try {
            gson.fromJson(Files.readString(metadataFile, StandardCharsets.UTF_8), StoredMetadata::class.java)
        } catch (_: Exception) {
            return null
        } ?: return null
        if (metadata.cacheKey != identity.cacheKey) return null
        val storedFingerprint = metadata.fingerprint ?: return null
        if (storedFingerprint != fingerprint) return null
        val snapshotFile = entry.resolve(SNAPSHOT_FILE)
        if (!Files.isRegularFile(snapshotFile)) return null
        val snapshotText = try {
            Files.readString(snapshotFile, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        if (metadata.snapshotSha256 != sha256Hex(snapshotText)) return null
        if (!isValidSnapshotJson(snapshotText)) return null
        return snapshotFile
    }

    fun migrateLegacy(
        identity: NullAwaySourceCacheIdentity,
        fingerprint: String,
        legacyFingerprints: Collection<String>,
    ): Path? {
        if (legacyFingerprints.isEmpty()) return null
        val entry = legacyEntryDir(identity)
        val metadataFile = entry.resolve(METADATA_FILE)
        if (!Files.isRegularFile(metadataFile)) return null
        val metadata = try {
            gson.fromJson(Files.readString(metadataFile, StandardCharsets.UTF_8), StoredMetadata::class.java)
        } catch (_: Exception) {
            return null
        } ?: return null
        if (metadata.cacheKey != identity.cacheKey) return null
        val storedFingerprint = metadata.fingerprint ?: return null
        if (storedFingerprint !in legacyFingerprints) return null
        val snapshotFile = entry.resolve(SNAPSHOT_FILE)
        if (!Files.isRegularFile(snapshotFile)) return null
        val snapshotText = try {
            Files.readString(snapshotFile, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        if (metadata.snapshotSha256 != sha256Hex(snapshotText)) return null
        if (!isValidSnapshotJson(snapshotText)) return null
        return store(identity, fingerprint, snapshotText)
    }

    fun store(
        identity: NullAwaySourceCacheIdentity,
        fingerprint: String,
        snapshotJson: String,
    ): Path {
        require(isValidSnapshotJson(snapshotJson)) { "Cannot cache invalid nullability snapshot JSON" }
        val existing = lookup(identity, fingerprint)
        if (existing != null) return existing
        val metadata = StoredMetadata(
            cacheKey = identity.cacheKey,
            sourceKind = identity.sourceKind,
            source = identity.source,
            commit = identity.commit,
            fingerprint = fingerprint,
            snapshotSha256 = sha256Hex(snapshotJson),
        )
        val entry = entryDir(identity, fingerprint)
        Files.createDirectories(root)
        val tempDir = Files.createTempDirectory(root, ".tmp-")
        try {
            Files.writeString(tempDir.resolve(SNAPSHOT_FILE), snapshotJson, StandardCharsets.UTF_8)
            Files.writeString(tempDir.resolve(METADATA_FILE), gson.toJson(metadata), StandardCharsets.UTF_8)
            var backup: Path? = null
            if (Files.exists(entry)) {
                backup = root.resolve(".old-${System.nanoTime()}-${Thread.currentThread().id}")
                try {
                    Files.move(entry, backup, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(entry, backup)
                }
            }
            try {
                try {
                    Files.move(tempDir, entry, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tempDir, entry)
                }
            } catch (e: java.nio.file.FileAlreadyExistsException) {
                deleteRecursively(tempDir)
                backup?.let { deleteRecursively(it) }
                return lookup(identity, fingerprint)
                    ?: throw IOException("Cache entry exists but is invalid: $entry", e)
            } catch (e: Exception) {
                backup?.let { old ->
                    if (!Files.exists(entry)) {
                        runCatching { Files.move(old, entry) }
                    }
                }
                throw e
            }
            backup?.let { deleteRecursively(it) }
        } catch (e: Exception) {
            deleteRecursively(tempDir)
            throw e
        }
        return lookup(identity, fingerprint)
            ?: throw IOException("Cached snapshot failed validation after store: $entry")
    }

    private fun isValidSnapshotJson(text: String): Boolean = try {
        val rootObject = JsonParser.parseString(text).asJsonObject
        rootObject.get("protocolVersion")?.asString == "0.1" &&
            rootObject.get("facts")?.isJsonArray == true
    } catch (_: Exception) {
        false
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private data class StoredMetadata(
        val cacheKey: String? = null,
        val sourceKind: String? = null,
        val source: String? = null,
        val commit: String? = null,
        val fingerprint: String? = null,
        val snapshotSha256: String? = null,
    )

    companion object {
        const val SNAPSHOT_FILE = "snapshot.json"
        const val METADATA_FILE = "metadata.json"

        fun defaultRoot(): Path {
            val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() }
                ?: error("Unable to determine the current user's home directory")
            return Path.of(home).resolve(".xlint").resolve("nullaway-source-models")
        }

        fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(StandardCharsets.UTF_8))

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        private val fileDigests = java.util.concurrent.ConcurrentHashMap<String, String>()

        fun sha256Hex(file: java.io.File): String {
            if (!file.isFile) return "missing:${file.absolutePath}"
            val cacheKey = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
            return fileDigests.computeIfAbsent(cacheKey) {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
        }
    }
}

internal object NullAwaySourceCacheFingerprints {
    fun forProject(
        extension: XLintNullAwayAnnotatorExtension,
        projectPathFromRoot: String,
        annotatorClasspath: Collection<java.io.File>,
        toolClasspath: Collection<java.io.File>,
    ): String {
        val classpath = annotatorClasspath
            .map { it.name to NullAwaySourceCache.sha256Hex(it) }
            .distinctBy { it.first }
            .sortedBy { it.first }
            .joinToString("\u0000") { "${it.first}:${it.second}" }
        val config = listOf(
            extension.buildCommand.orNull.orEmpty().trim(),
            extension.nullableAnnotation.get(),
            extension.initializer.get(),
            extension.suppressRemainingAnnotation.get(),
            extension.languageLevel.get(),
            projectPathFromRoot.trim(),
            classpath,
            if (extension.useCache.get()) {
                NullAwaySnapshotConverterFingerprint.compute(toolClasspath)
            } else {
                "cache-disabled"
            },
        ).joinToString("\u0000")
        return NullAwaySourceCacheFingerprint(
            protocolVersion = "0.1",
            nullAwayVersion = "target-build-configured",
            annotatorVersion = extension.version.get(),
            errorProneVersion = "target-build-configured",
            jdkVersion = System.getProperty("java.version") ?: "unknown",
            configFingerprint = NullAwaySourceCache.sha256Hex(config),
        ).canonicalString()
    }

    fun legacyProjectFingerprints(
        extension: XLintNullAwayAnnotatorExtension,
        projectPathFromRoot: String,
        annotatorClasspath: Collection<java.io.File>,
        toolClasspath: Collection<java.io.File>,
    ): List<String> {
        val oldConfigFields = listOf(
            extension.buildCommand.orNull.orEmpty().trim(),
            extension.nullableAnnotation.get(),
            extension.initializer.get(),
            extension.suppressRemainingAnnotation.get(),
            extension.languageLevel.get(),
            projectPathFromRoot.trim(),
        )
        val oldConfig = oldConfigFields.joinToString("\u0000")
        val oldConfigHash = NullAwaySourceCache.sha256Hex(oldConfig)
        val jdk = System.getProperty("java.version") ?: "unknown"
        val annotatorVersion = extension.version.get()
        val base7 = listOf(
            "0.1",
            "target-build-configured",
            annotatorVersion,
            "target-build-configured",
            jdk,
            oldConfigHash,
        )
        val intermediateClasspath = annotatorClasspath
            .map { it.absolutePath to (if (it.isFile) it.length() else -1L) }
            .distinctBy { it.first }
            .sortedBy { it.first }
            .joinToString("\u0000") { "${it.first}:${it.second}" }
        val intermediateConfig = (oldConfigFields + listOf(
            intermediateClasspath,
            NullAwaySnapshotConverterFingerprint.compute(toolClasspath),
        )).joinToString("\u0000")
        val intermediate6 = listOf(
            "0.1",
            "target-build-configured",
            annotatorVersion,
            "target-build-configured",
            jdk,
            NullAwaySourceCache.sha256Hex(intermediateConfig),
        ).joinToString("\u0000")

        val old7 = toolClasspath.map { tool ->
            val classpath = (annotatorClasspath + listOf(tool))
                .map { it.absolutePath to (if (it.isFile) it.length() else -1L) }
                .distinctBy { it.first }
                .sortedBy { it.first }
                .joinToString("\u0000") { "${it.first}:${it.second}" }
            (base7 + NullAwaySourceCache.sha256Hex(classpath)).joinToString("\u0000")
        }
        return (listOf(intermediate6) + old7).distinct()
    }
}

/**
 * Fingerprints only the snapshot converter implementation and its protocol
 * model classes. XLint's analysis code (processors, backends, JavaSubjects,
 * etc.) is a consumer of these snapshots and must not invalidate them.
 */
internal object NullAwaySnapshotConverterFingerprint {
    private val CONVERTER_CLASS_PREFIXES = listOf(
        "com/github/tnoalex/runner/NullAwayAnnotatorSnapshotConverter",
        "com/github/tnoalex/runner/NullAwayAnnotatorSnapshotConverterKt",
        "io/github/xyzboom/xlint/analysis/AnalysisProtocolKt",
        "io/github/xyzboom/xlint/analysis/NullabilitySnapshotJson",
        "io/github/xyzboom/xlint/analysis/NullabilitySnapshot",
        "io/github/xyzboom/xlint/analysis/NullabilityFact",
        "io/github/xyzboom/xlint/analysis/Subject",
        "io/github/xyzboom/xlint/analysis/Element",
        "io/github/xyzboom/xlint/analysis/JavaNullability",
        "io/github/xyzboom/xlint/analysis/SnapshotJsonFields",
    )

    fun compute(toolClasspath: Collection<java.io.File>): String {
        val entries = TreeMap<String, ByteArray>()
        for (file in toolClasspath) {
            if (file.isFile && file.name.endsWith(".jar")) {
                ZipFile(file).use { zip ->
                    val zipEntries = zip.entries()
                    while (zipEntries.hasMoreElements()) {
                        val entry = zipEntries.nextElement()
                        if (entry.isDirectory || !isConverterClass(entry.name)) continue
                        entries.putIfAbsent(entry.name, zip.getInputStream(entry).use { it.readBytes() })
                    }
                }
            } else if (file.isDirectory) {
                val root = file.toPath()
                java.nio.file.Files.walk(root).use { stream ->
                    stream.filter { java.nio.file.Files.isRegularFile(it) }.forEach { path ->
                        val entryName = root.relativize(path).toString().replace(java.io.File.separatorChar, '/')
                        if (isConverterClass(entryName)) {
                            entries.putIfAbsent(entryName, java.nio.file.Files.readAllBytes(path))
                        }
                    }
                }
            }
        }
        check(entries.isNotEmpty()) {
            "No NullAway snapshot converter classes found in tool classpath: " +
                toolClasspath.joinToString { it.absolutePath }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        for ((name, bytes) in entries) {
            digest.update(name.toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isConverterClass(entryName: String): Boolean {
        if (!entryName.endsWith(".class")) return false
        val className = entryName.removeSuffix(".class")
        return CONVERTER_CLASS_PREFIXES.any { prefix ->
            className == prefix || className.startsWith(prefix + "$")
        }
    }
}

internal object NullAwayLocalGitIdentity {
    /**
     * Returns null when [projectDir] is not a clean git worktree; the caller
     * must then bypass the cache and run the normal analyzer pipeline.
     */
    fun resolve(projectDir: Path): NullAwaySourceCacheIdentity? {
        val root = projectDir.toAbsolutePath().normalize()
        if (!Files.isDirectory(root)) return null
        val gitRoot = runGit(listOf("rev-parse", "--show-toplevel"), root)?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val status = runGit(listOf("status", "--porcelain", "--untracked-files=all"), root) ?: return null
        if (status.isNotBlank()) return null
        val commit = runGit(listOf("rev-parse", "HEAD"), root)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return NullAwaySourceCacheIdentity(
            // Key on the repository root path plus the commit, not on a
            // build-directory-specific path.
            cacheKey = "local:${Path.of(gitRoot).toAbsolutePath().normalize()}:$commit",
            sourceKind = "local-git",
            source = Path.of(gitRoot).toAbsolutePath().normalize().toString(),
            commit = commit,
        )
    }

    fun isGitAvailable(): Boolean = try {
        val process = ProcessBuilder("git", "--version")
            .redirectErrorStream(true)
            .start()
        process.inputStream.use { it.readBytes() }
        process.waitFor() == 0
    } catch (_: Exception) {
        false
    }

    private fun runGit(args: List<String>, directory: Path): String? = try {
        val process = ProcessBuilder(listOf("git") + args)
            .directory(directory.toFile())
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        if (process.waitFor() == 0) output else null
    } catch (_: Exception) {
        null
    }
}
