package com.github.tnoalex.runner

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

private val SHA256_HEX = Regex("[0-9a-fA-F]{64}")

/**
 * Stable identity of a dependency source used as the primary cache key.
 *
 * The key intentionally contains no credentials and never a mutable branch
 * name for git sources.
 */
sealed interface DependencySourceIdentity {
    val cacheKey: String
}

data class LocalGitIdentity(
    val path: Path,
    val commit: String,
) : DependencySourceIdentity {
    override val cacheKey: String
        get() = "local:${path.toAbsolutePath().normalize()}:${commit.trim()}"
}

data class RemoteGitIdentity(
    val url: String,
    val commit: String,
) : DependencySourceIdentity {
    override val cacheKey: String
        get() = "remote:${DependencySourceSnapshotCache.normalizeRemoteGitUrl(url)}:${commit.trim()}"
}

data class MavenSourceJarIdentity(
    val group: String,
    val artifact: String,
    val version: String,
    val sha256: String,
) : DependencySourceIdentity {
    override val cacheKey: String
        get() = "maven:${group.trim()}:${artifact.trim()}:${version.trim()}:sources:${sha256.trim().lowercase()}"

    init {
        require(group.isNotBlank() && artifact.isNotBlank() && version.isNotBlank()) {
            "Maven source identity requires group, artifact and version"
        }
        require(SHA256_HEX.matches(sha256.trim())) {
            "Maven source identity requires a SHA-256 digest"
        }
    }
}

/**
 * Validity fingerprint for an analyzed snapshot. Source identity alone is not
 * sufficient: analyzer versions, JDK, compile classpath and analysis options
 * can change the emitted facts for the same source commit.
 */
data class SourceAnalysisFingerprint(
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

data class DependencySourceSnapshotMetadata(
    val cacheKey: String,
    val sourceKind: String,
    val source: String,
    val commit: String? = null,
    val fingerprint: SourceAnalysisFingerprint,
    val snapshotSha256: String,
)

/**
 * Cache of XAP nullability snapshots produced by NullAwayAnnotator from
 * dependency sources. Entries are written atomically and are considered a hit
 * only after metadata, fingerprint and minimal snapshot validation succeed.
 */
class DependencySourceSnapshotCache(
    private val root: Path,
) {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    fun entryDir(identity: DependencySourceIdentity): Path =
        root.resolve(sha256Hex(identity.cacheKey))

    fun snapshotPath(identity: DependencySourceIdentity): Path =
        entryDir(identity).resolve(SNAPSHOT_FILE)

    fun metadataPath(identity: DependencySourceIdentity): Path =
        entryDir(identity).resolve(METADATA_FILE)

    /**
     * Returns the cached snapshot path only when the identity, analyzer
     * fingerprint and minimal snapshot structure are valid. Missing or corrupt
     * entries are cache misses.
     */
    fun lookup(
        identity: DependencySourceIdentity,
        fingerprint: SourceAnalysisFingerprint,
    ): Path? {
        val entry = entryDir(identity)
        val metadataFile = entry.resolve(METADATA_FILE)
        if (!Files.isRegularFile(metadataFile)) return null
        val metadata = try {
            gson.fromJson(Files.readString(metadataFile, StandardCharsets.UTF_8), StoredMetadata::class.java)
        } catch (_: Exception) {
            return null
        } ?: return null
        val storedFingerprint = metadata.fingerprint?.toFingerprint() ?: return null
        if (metadata.cacheKey != identity.cacheKey) return null
        if (!storedFingerprint.matches(fingerprint)) return null
        val snapshotFile = entry.resolve(SNAPSHOT_FILE)
        if (!Files.isRegularFile(snapshotFile)) return null
        val snapshotText = try {
            Files.readString(snapshotFile, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        val actualHash = try {
            sha256Hex(snapshotText)
        } catch (_: Exception) {
            return null
        }
        if (metadata.snapshotSha256 != actualHash) return null
        if (!isValidSnapshotJson(snapshotText)) return null
        return snapshotFile
    }

    /**
     * Stores [snapshotJson] under [identity] after validating its basic XAP
     * structure. The write is atomic from the cache reader's perspective.
     */
    fun store(
        identity: DependencySourceIdentity,
        fingerprint: SourceAnalysisFingerprint,
        snapshotJson: String,
    ): Path {
        require(isValidSnapshotJson(snapshotJson)) {
            "Cannot cache invalid nullability snapshot JSON"
        }
        val metadata = DependencySourceSnapshotMetadata(
            cacheKey = identity.cacheKey,
            sourceKind = identity.kind(),
            source = identity.sourceDescription(),
            commit = identity.commit(),
            fingerprint = fingerprint,
            snapshotSha256 = sha256Hex(snapshotJson),
        )
        val entry = entryDir(identity)
        val existing = lookup(identity, fingerprint)
        if (existing != null) return existing

        Files.createDirectories(root)
        val tempDir = Files.createTempDirectory(root, ".tmp-")
        try {
            Files.writeString(
                tempDir.resolve(SNAPSHOT_FILE),
                snapshotJson,
                StandardCharsets.UTF_8,
            )
            Files.writeString(
                tempDir.resolve(METADATA_FILE),
                gson.toJson(StoredMetadata.from(metadata)),
                StandardCharsets.UTF_8,
            )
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
                // Another concurrent writer won the race; reuse it if valid.
                deleteRecursively(tempDir)
                backup?.let { deleteRecursively(it) }
                return lookup(identity, fingerprint)
                    ?: throw IOException("Cache entry exists but is invalid: $entry", e)
            } catch (e: Exception) {
                backup?.let { old ->
                    if (!Files.exists(entry)) runCatching { Files.move(old, entry) }
                }
                throw e
            }
            backup?.let { deleteRecursively(it) }
        } catch (e: Exception) {
            deleteRecursively(tempDir)
            throw e
        }
        val stored = lookup(identity, fingerprint)
        if (stored == null) {
            throw IOException("Cached snapshot failed validation after store: $entry")
        }
        return stored
    }

    private fun DependencySourceIdentity.kind(): String = when (this) {
        is LocalGitIdentity -> "local-git"
        is RemoteGitIdentity -> "remote-git"
        is MavenSourceJarIdentity -> "maven-source-jar"
    }

    private fun DependencySourceIdentity.sourceDescription(): String = when (this) {
        is LocalGitIdentity -> path.toAbsolutePath().normalize().toString()
        is RemoteGitIdentity -> normalizeRemoteGitUrl(url)
        is MavenSourceJarIdentity -> "$group:$artifact:$version:sources"
    }

    private fun DependencySourceIdentity.commit(): String? = when (this) {
        is LocalGitIdentity -> commit
        is RemoteGitIdentity -> commit
        is MavenSourceJarIdentity -> null
    }

    private fun isValidSnapshotJson(text: String): Boolean = try {
        val rootObject = JsonParser.parseString(text).asJsonObject
        val protocolVersion = rootObject.get("protocolVersion")?.asString
        val facts = rootObject.get("facts")
        protocolVersion == "0.1" && facts != null && facts.isJsonArray
    } catch (_: Exception) {
        false
    }

    private fun SourceAnalysisFingerprint.matches(other: SourceAnalysisFingerprint): Boolean =
        canonicalString() == other.canonicalString()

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
        val fingerprint: StoredFingerprint? = null,
        val snapshotSha256: String? = null,
    ) {
        companion object {
            fun from(metadata: DependencySourceSnapshotMetadata): StoredMetadata =
                StoredMetadata(
                    cacheKey = metadata.cacheKey,
                    sourceKind = metadata.sourceKind,
                    source = metadata.source,
                    commit = metadata.commit,
                    fingerprint = StoredFingerprint.from(metadata.fingerprint),
                    snapshotSha256 = metadata.snapshotSha256,
                )
        }
    }

    private data class StoredFingerprint(
        val protocolVersion: String? = null,
        val nullAwayVersion: String? = null,
        val annotatorVersion: String? = null,
        val errorProneVersion: String? = null,
        val jdkVersion: String? = null,
        val configFingerprint: String? = null,
        val classpathFingerprint: String? = null,
    ) {
        fun toFingerprint(): SourceAnalysisFingerprint = SourceAnalysisFingerprint(
            protocolVersion = protocolVersion.orEmpty(),
            nullAwayVersion = nullAwayVersion.orEmpty(),
            annotatorVersion = annotatorVersion.orEmpty(),
            errorProneVersion = errorProneVersion.orEmpty(),
            jdkVersion = jdkVersion.orEmpty(),
            configFingerprint = configFingerprint.orEmpty(),
            classpathFingerprint = classpathFingerprint.orEmpty(),
        )

        companion object {
            fun from(fingerprint: SourceAnalysisFingerprint): StoredFingerprint =
                StoredFingerprint(
                    protocolVersion = fingerprint.protocolVersion,
                    nullAwayVersion = fingerprint.nullAwayVersion,
                    annotatorVersion = fingerprint.annotatorVersion,
                    errorProneVersion = fingerprint.errorProneVersion,
                    jdkVersion = fingerprint.jdkVersion,
                    configFingerprint = fingerprint.configFingerprint,
                    classpathFingerprint = fingerprint.classpathFingerprint,
                )
        }
    }

    companion object {
        const val SNAPSHOT_FILE = "snapshot.json"
        const val METADATA_FILE = "metadata.json"

        fun defaultCacheRoot(): Path {
            val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() }
                ?: error("Unable to determine the current user's home directory")
            return Path.of(home).resolve(".xlint").resolve("nullaway-source-models")
        }

        fun normalizeRemoteGitUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            val withoutCredentials = if (trimmed.contains("://")) {
                val schemeEnd = trimmed.indexOf("://")
                val scheme = trimmed.substring(0, schemeEnd).lowercase()
                val rest = trimmed.substring(schemeEnd + 3)
                val hostSlash = rest.indexOf('/')
                val authority = if (hostSlash < 0) rest else rest.substring(0, hostSlash)
                val path = if (hostSlash < 0) "" else rest.substring(hostSlash)
                val hostPort = authority.substringAfterLast('@').lowercase()
                "$scheme://$hostPort$path"
            } else {
                // SCP-like git@host:owner/repo.git: drop only the user part.
                if ('@' in trimmed) trimmed.substringAfter('@') else trimmed
            }
            return (if (withoutCredentials.endsWith(".git")) withoutCredentials.dropLast(4) else withoutCredentials)
                .trimEnd('/')
        }

        fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(StandardCharsets.UTF_8))

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun sha256Hex(path: Path): String = Files.newInputStream(path).use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
