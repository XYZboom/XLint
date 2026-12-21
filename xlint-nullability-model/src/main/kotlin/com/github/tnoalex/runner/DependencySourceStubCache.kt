package com.github.tnoalex.runner

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

private val SHA256_HEX = Regex("[0-9a-fA-F]{64}")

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
        get() = "remote:${DependencySourceCache.normalizeRemoteGitUrl(url)}:${commit.trim()}"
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

/** Validity fingerprint for an annotated dependency stub JAR. */
data class DependencyStubFingerprint(
    val cacheFormatVersion: String,
    val nullAwayVersion: String,
    val annotatorVersion: String,
    val errorProneVersion: String,
    val jdkVersion: String,
    val configFingerprint: String,
    val classpathFingerprint: String,
) {
    fun canonicalString(): String = listOf(
        cacheFormatVersion,
        nullAwayVersion,
        annotatorVersion,
        errorProneVersion,
        jdkVersion,
        configFingerprint,
        classpathFingerprint,
    ).joinToString("\u0000")
}

data class DependencyStubMetadata(
    val cacheKey: String,
    val sourceKind: String,
    val source: String,
    val commit: String? = null,
    val fingerprint: DependencyStubFingerprint,
    val artifactSha256: String,
)

/**
 * Cache of annotated stub JARs produced by NullAwayAnnotator from dependency
 * sources. Entries are written atomically and are a hit only after metadata,
 * fingerprint and JAR header validation succeed.
 */
class DependencySourceStubCache(
    private val root: Path,
) {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    fun entryDir(identity: DependencySourceIdentity): Path =
        root.resolve(DependencySourceCache.sha256Hex(identity.cacheKey))

    fun stubPath(identity: DependencySourceIdentity): Path =
        entryDir(identity).resolve(STUB_FILE)

    fun metadataPath(identity: DependencySourceIdentity): Path =
        entryDir(identity).resolve(METADATA_FILE)

    fun lookup(
        identity: DependencySourceIdentity,
        fingerprint: DependencyStubFingerprint,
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
        if (storedFingerprint.canonicalString() != fingerprint.canonicalString()) return null
        val stubFile = entry.resolve(STUB_FILE)
        if (!Files.isRegularFile(stubFile)) return null
        val bytes = try {
            Files.readAllBytes(stubFile)
        } catch (_: Exception) {
            return null
        }
        if (metadata.artifactSha256 != DependencySourceCache.sha256Hex(bytes)) return null
        if (!isValidStubJar(bytes)) return null
        return stubFile
    }

    fun store(
        identity: DependencySourceIdentity,
        fingerprint: DependencyStubFingerprint,
        artifact: ByteArray,
    ): Path {
        require(isValidStubJar(artifact)) { "Cannot cache invalid nullability stub JAR" }
        val metadata = DependencyStubMetadata(
            cacheKey = identity.cacheKey,
            sourceKind = identity.kind(),
            source = identity.sourceDescription(),
            commit = identity.commit(),
            fingerprint = fingerprint,
            artifactSha256 = DependencySourceCache.sha256Hex(artifact),
        )
        val entry = entryDir(identity)
        val existing = lookup(identity, fingerprint)
        if (existing != null) return existing

        Files.createDirectories(root)
        val tempDir = Files.createTempDirectory(root, ".tmp-")
        try {
            Files.write(tempDir.resolve(STUB_FILE), artifact)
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
                deleteRecursively(tempDir)
                backup?.let { deleteRecursively(it) }
                return lookup(identity, fingerprint)
                    ?: throw IOException("Cache entry exists but is invalid: $entry", e)
            } catch (e: Exception) {
                backup?.let { old -> if (!Files.exists(entry)) runCatching { Files.move(old, entry) } }
                throw e
            }
            backup?.let { deleteRecursively(it) }
        } catch (e: Exception) {
            deleteRecursively(tempDir)
            throw e
        }
        val stored = lookup(identity, fingerprint)
        if (stored == null) throw IOException("Cached stub failed validation after store: $entry")
        return stored
    }

    private fun DependencySourceIdentity.kind(): String = when (this) {
        is LocalGitIdentity -> "local-git"
        is RemoteGitIdentity -> "remote-git"
        is MavenSourceJarIdentity -> "maven-source-jar"
    }

    private fun DependencySourceIdentity.sourceDescription(): String = when (this) {
        is LocalGitIdentity -> path.toAbsolutePath().normalize().toString()
        is RemoteGitIdentity -> DependencySourceCache.normalizeRemoteGitUrl(url)
        is MavenSourceJarIdentity -> "$group:$artifact:$version:sources"
    }

    private fun DependencySourceIdentity.commit(): String? = when (this) {
        is LocalGitIdentity -> commit
        is RemoteGitIdentity -> commit
        is MavenSourceJarIdentity -> null
    }

    private fun isValidStubJar(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte()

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
        val artifactSha256: String? = null,
    ) {
        companion object {
            fun from(metadata: DependencyStubMetadata): StoredMetadata =
                StoredMetadata(
                    cacheKey = metadata.cacheKey,
                    sourceKind = metadata.sourceKind,
                    source = metadata.source,
                    commit = metadata.commit,
                    fingerprint = StoredFingerprint.from(metadata.fingerprint),
                    artifactSha256 = metadata.artifactSha256,
                )
        }
    }

    private data class StoredFingerprint(
        val cacheFormatVersion: String? = null,
        val nullAwayVersion: String? = null,
        val annotatorVersion: String? = null,
        val errorProneVersion: String? = null,
        val jdkVersion: String? = null,
        val configFingerprint: String? = null,
        val classpathFingerprint: String? = null,
    ) {
        fun toFingerprint(): DependencyStubFingerprint = DependencyStubFingerprint(
            cacheFormatVersion = cacheFormatVersion.orEmpty(),
            nullAwayVersion = nullAwayVersion.orEmpty(),
            annotatorVersion = annotatorVersion.orEmpty(),
            errorProneVersion = errorProneVersion.orEmpty(),
            jdkVersion = jdkVersion.orEmpty(),
            configFingerprint = configFingerprint.orEmpty(),
            classpathFingerprint = classpathFingerprint.orEmpty(),
        )

        companion object {
            fun from(fingerprint: DependencyStubFingerprint): StoredFingerprint =
                StoredFingerprint(
                    cacheFormatVersion = fingerprint.cacheFormatVersion,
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
        const val STUB_FILE = "stub.jar"
        const val METADATA_FILE = "metadata.json"

        fun defaultCacheRoot(): Path {
            val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() }
                ?: error("Unable to determine the current user's home directory")
            return Path.of(home).resolve(".xlint").resolve("nullaway-source-models")
        }
    }
}

object DependencySourceCache {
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
            val at = trimmed.indexOf('@')
            val colon = trimmed.indexOf(':')
            if (at in 0 until colon) trimmed.substring(colon + 1) else trimmed
        }
        return withoutCredentials.trimEnd('/')
    }

    fun sha256Hex(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(text: String): String =
        sha256Hex(text.toByteArray(StandardCharsets.UTF_8))

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
