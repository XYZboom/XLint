package io.github.xyzboom.xlint.gradle

import com.google.gson.GsonBuilder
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
 * Persistent cache for NullAwayAnnotator annotated stub JARs stored under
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
    val cacheFormatVersion: String,
    val nullAwayVersion: String,
    val annotatorVersion: String,
    val errorProneVersion: String,
    val jdkVersion: String,
    val configFingerprint: String,
) {
    fun canonicalString(): String = listOf(
        cacheFormatVersion,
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

    fun entryDir(identity: NullAwaySourceCacheIdentity, fingerprint: String): Path =
        root.resolve(sha256Hex(identity.cacheKey + "\u0000" + fingerprint))

    fun artifactPath(identity: NullAwaySourceCacheIdentity, fingerprint: String): Path =
        entryDir(identity, fingerprint).resolve(ARTIFACT_FILE)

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
        val artifactFile = entry.resolve(ARTIFACT_FILE)
        if (!Files.isRegularFile(artifactFile)) return null
        val artifactBytes = try {
            Files.readAllBytes(artifactFile)
        } catch (_: Exception) {
            return null
        }
        if (metadata.artifactSha256 != sha256Hex(artifactBytes)) return null
        if (!isValidStubJar(artifactBytes)) return null
        return artifactFile
    }

    fun store(
        identity: NullAwaySourceCacheIdentity,
        fingerprint: String,
        artifact: ByteArray,
    ): Path {
        require(isValidStubJar(artifact)) { "Cannot cache invalid nullability stub JAR" }
        val existing = lookup(identity, fingerprint)
        if (existing != null) return existing
        val metadata = StoredMetadata(
            cacheKey = identity.cacheKey,
            sourceKind = identity.sourceKind,
            source = identity.source,
            commit = identity.commit,
            fingerprint = fingerprint,
            artifactSha256 = sha256Hex(artifact),
        )
        val entry = entryDir(identity, fingerprint)
        Files.createDirectories(root)
        val tempDir = Files.createTempDirectory(root, ".tmp-")
        try {
            Files.write(tempDir.resolve(ARTIFACT_FILE), artifact)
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
            ?: throw IOException("Cached stub failed validation after store: $entry")
    }

    private fun isValidStubJar(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        return bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte()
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
        val artifactSha256: String? = null,
    )

    companion object {
        const val ARTIFACT_FILE = "stub.jar"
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
            extension.suppressRemainingErrors.get().toString(),
            extension.suppressRemainingAnnotation.get(),
            extension.languageLevel.get(),
            projectPathFromRoot.trim(),
            classpath,
            if (extension.useCache.get()) {
                NullAwayStubConverterFingerprint.compute(toolClasspath)
            } else {
                "cache-disabled"
            },
        ).joinToString("\u0000")
        return NullAwaySourceCacheFingerprint(
            cacheFormatVersion = "stub-1",
            nullAwayVersion = "target-build-configured",
            annotatorVersion = extension.version.get(),
            errorProneVersion = "target-build-configured",
            jdkVersion = System.getProperty("java.version") ?: "unknown",
            configFingerprint = NullAwaySourceCache.sha256Hex(config),
        ).canonicalString()
    }
}

/**
 * Fingerprints only the snapshot converter implementation and its protocol
 * model classes. XLint's analysis code (processors, backends, JavaSubjects,
 * etc.) is a consumer of these snapshots and must not invalidate them.
 */
internal object NullAwayStubConverterFingerprint {
    private val CONVERTER_CLASS_PREFIXES = listOf(
        "com/github/tnoalex/runner/NullAwayAnnotatorStubConverter",
        "com/github/tnoalex/runner/NullAwayAnnotatorStubConverterKt",
        "com/github/tnoalex/runner/NullabilityOverlayBuilder",
        "com/github/tnoalex/runner/StubFact",
        "com/github/tnoalex/runner/StubFactKt",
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
            "No NullAway stub converter classes found in tool classpath: " +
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
