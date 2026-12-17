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
    val classpathFingerprint: String,
) {
    fun canonicalString(): String = listOf(
        protocolVersion,
        nullAwayVersion,
        annotatorVersion,
        errorProneVersion,
        jdkVersion,
        configFingerprint,
        classpathFingerprint,
    ).joinToString("\u0000")
}

internal class NullAwaySourceCache(
    val root: Path,
) {
    private val gson = GsonBuilder().setPrettyPrinting().create()

    fun entryDir(identity: NullAwaySourceCacheIdentity): Path =
        root.resolve(sha256Hex(identity.cacheKey))

    fun snapshotPath(identity: NullAwaySourceCacheIdentity): Path =
        entryDir(identity).resolve(SNAPSHOT_FILE)

    fun metadataPath(identity: NullAwaySourceCacheIdentity): Path =
        entryDir(identity).resolve(METADATA_FILE)

    fun lookup(
        identity: NullAwaySourceCacheIdentity,
        fingerprint: String,
    ): Path? {
        val entry = entryDir(identity)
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
        val entry = entryDir(identity)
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
    }
}

internal object NullAwaySourceCacheFingerprints {
    fun forProject(
        extension: XLintNullAwayAnnotatorExtension,
        projectPathFromRoot: String,
        annotatorClasspath: Collection<java.io.File>,
        toolClasspath: Collection<java.io.File>,
    ): String {
        val config = listOf(
            extension.buildCommand.orNull.orEmpty().trim(),
            extension.nullableAnnotation.get(),
            extension.initializer.get(),
            extension.suppressRemainingAnnotation.get(),
            extension.languageLevel.get(),
            projectPathFromRoot.trim(),
        ).joinToString("\u0000")
        val classpath = (annotatorClasspath + toolClasspath)
            .map { it.absolutePath to (if (it.isFile) it.length() else -1L) }
            .distinctBy { it.first }
            .sortedBy { it.first }
            .joinToString("\u0000") { "${it.first}:${it.second}" }
        return NullAwaySourceCacheFingerprint(
            protocolVersion = "0.1",
            nullAwayVersion = "target-build-configured",
            annotatorVersion = extension.version.get(),
            errorProneVersion = "target-build-configured",
            jdkVersion = System.getProperty("java.version") ?: "unknown",
            configFingerprint = NullAwaySourceCache.sha256Hex(config),
            classpathFingerprint = NullAwaySourceCache.sha256Hex(classpath),
        ).canonicalString()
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
