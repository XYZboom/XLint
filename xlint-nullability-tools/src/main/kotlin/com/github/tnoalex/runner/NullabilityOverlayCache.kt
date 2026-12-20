package com.github.tnoalex.runner

import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.NullabilityFact
import io.github.xyzboom.xlint.analysis.NullabilitySnapshot
import io.github.xyzboom.xlint.analysis.Subject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Content-addressed cache for annotated nullability overlays.
 *
 * Fingerprints cover the source kind and content hash, the canonical sorted
 * fact list, and the annotation format/version emitted by
 * [NullabilityOverlayBuilder]. Entries live at a deterministic path derived
 * from the fingerprint and are written atomically from a temporary directory;
 * existing entries are never rewritten or removed.
 */
class NullabilityOverlayCache(
    private val cacheDir: Path,
) {
    init {
        runCatching { cleanupStaleTempDirs() }
    }

    private fun cleanupStaleTempDirs() {
        if (!Files.isDirectory(cacheDir)) return
        val cutoff = System.currentTimeMillis() - STALE_TEMP_MAX_AGE_MILLIS
        Files.newDirectoryStream(cacheDir, ".tmp-*").use { entries ->
            for (entry in entries) {
                try {
                    if (Files.getLastModifiedTime(entry).toMillis() < cutoff) {
                        deleteRecursively(entry)
                    }
                } catch (_: IOException) {
                    // Cleanup is best-effort; a live writer may still own the directory.
                }
            }
        }
    }

    data class CachedOverlayResult(
        val overlayPath: Path,
        val cacheHit: Boolean,
        val classCount: Int,
        val annotationsWritten: Int,
        val skippedFacts: Int,
        val fingerprint: String,
    )

    private data class Metadata(
        val fingerprint: String,
        val classCount: Int,
        val annotationsWritten: Int,
        val skippedFacts: Int,
    )

    fun buildJar(
        sourceJar: Path,
        facts: Collection<NullabilityFact>,
    ): CachedOverlayResult {
        require(Files.isRegularFile(sourceJar)) { "Source jar does not exist: $sourceJar" }
        val fingerprint = fingerprint(SOURCE_JAR, sha256File(sourceJar), facts)
        return getOrCreate(fingerprint, JAR_OUTPUT, overlayIsDirectory = false) { tempDir, overlay ->
            val result = NullabilityOverlayBuilder.buildJar(sourceJar, facts, overlay)
            Metadata(fingerprint, result.classCount, result.annotationsWritten, result.skippedFacts)
        }
    }

    fun buildJar(
        sourceJar: Path,
        snapshot: NullabilitySnapshot,
    ): CachedOverlayResult = buildJar(sourceJar, snapshot.facts)

    fun buildClassesDir(
        sourceClassesDir: Path,
        facts: Collection<NullabilityFact>,
    ): CachedOverlayResult {
        require(Files.isDirectory(sourceClassesDir)) {
            "Source classes directory does not exist: $sourceClassesDir"
        }
        val fingerprint = fingerprint(SOURCE_DIR, sha256Directory(sourceClassesDir), facts)
        return getOrCreate(fingerprint, DIR_OUTPUT, overlayIsDirectory = true) { _, overlay ->
            val result = NullabilityOverlayBuilder.buildClassesDir(sourceClassesDir, facts, overlay)
            Metadata(fingerprint, result.classCount, result.annotationsWritten, result.skippedFacts)
        }
    }

    fun buildClassesDir(
        sourceClassesDir: Path,
        snapshot: NullabilitySnapshot,
    ): CachedOverlayResult = buildClassesDir(sourceClassesDir, snapshot.facts)

    fun buildAar(
        sourceAar: Path,
        facts: Collection<NullabilityFact>,
    ): CachedOverlayResult {
        require(Files.isRegularFile(sourceAar)) { "Source aar does not exist: $sourceAar" }
        val fingerprint = fingerprint(SOURCE_AAR, sha256File(sourceAar), facts)
        return getOrCreate(fingerprint, AAR_OUTPUT, overlayIsDirectory = false) { _, overlay ->
            val result = NullabilityOverlayBuilder.buildAar(sourceAar, facts, overlay)
            Metadata(fingerprint, result.classCount, result.annotationsWritten, result.skippedFacts)
        }
    }

    fun buildAar(
        sourceAar: Path,
        snapshot: NullabilitySnapshot,
    ): CachedOverlayResult = buildAar(sourceAar, snapshot.facts)

    /** Deterministic cache entry directory for a source/facts pair. */
    fun fingerprint(
        sourceKind: String,
        sourceSha256: String,
        facts: Collection<NullabilityFact>,
    ): String {
        val canonicalFacts = facts
            .map(::canonicalFact)
            .sorted()
            .joinToString("\n") { lengthPrefixed(it) }
        val digest = MessageDigest.getInstance("SHA-256")
        fun update(value: String) {
            digest.update(lengthPrefixed(value).toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
        }
        update(ANNOTATION_FORMAT)
        update(sourceKind)
        update(sourceSha256)
        update(sha256Hex(canonicalFacts))
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun getOrCreate(
        fingerprint: String,
        overlayFileName: String,
        overlayIsDirectory: Boolean,
        build: (Path, Path) -> Metadata,
    ): CachedOverlayResult {
        val entryDir = cacheDir.resolve(fingerprint)
        readCached(entryDir, overlayFileName, overlayIsDirectory, fingerprint, cacheHit = true)?.let {
            return it
        }
        if (Files.exists(entryDir)) {
            // A partial or corrupt published entry must not poison this
            // fingerprint forever. Remove it and rebuild from the temp dir.
            runCatching { deleteRecursively(entryDir) }
                .onFailure { throw IOException("Unable to remove invalid cache entry: $entryDir", it) }
        }
        Files.createDirectories(cacheDir)
        val tempDir = Files.createTempDirectory(cacheDir, ".tmp-")
        try {
            val overlayTemp = tempDir.resolve(overlayFileName)
            val metadata = build(tempDir, overlayTemp)
            writeMetadata(tempDir.resolve(METADATA_FILE), metadata)
            if (Files.exists(entryDir)) {
                deleteRecursively(tempDir)
                return readCached(entryDir, overlayFileName, overlayIsDirectory, fingerprint, cacheHit = true)
                    ?: throw IOException("Cache entry exists but is invalid: $entryDir")
            }
            try {
                try {
                    Files.move(tempDir, entryDir, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tempDir, entryDir)
                }
            } catch (e: IOException) {
                // A concurrent writer may have won the race; never overwrite an existing entry.
                deleteRecursively(tempDir)
                if (Files.exists(entryDir)) {
                    return readCached(entryDir, overlayFileName, overlayIsDirectory, fingerprint, cacheHit = true)
                        ?: throw IOException("Cache entry exists but is invalid: $entryDir", e)
                }
                throw e
            }
            return CachedOverlayResult(
                overlayPath = entryDir.resolve(overlayFileName),
                cacheHit = false,
                classCount = metadata.classCount,
                annotationsWritten = metadata.annotationsWritten,
                skippedFacts = metadata.skippedFacts,
                fingerprint = fingerprint,
            )
        } catch (t: Throwable) {
            deleteRecursively(tempDir)
            throw t
        }
    }

    private fun readCached(
        entryDir: Path,
        overlayFileName: String,
        overlayIsDirectory: Boolean,
        fingerprint: String,
        cacheHit: Boolean,
    ): CachedOverlayResult? {
        val overlayPath = entryDir.resolve(overlayFileName)
        val overlayPresent = if (overlayIsDirectory) {
            Files.isDirectory(overlayPath)
        } else {
            Files.isRegularFile(overlayPath)
        }
        if (!overlayPresent) return null
        val metadata = readMetadata(entryDir.resolve(METADATA_FILE)) ?: return null
        if (metadata.fingerprint != fingerprint) return null
        return CachedOverlayResult(
            overlayPath = overlayPath,
            cacheHit = cacheHit,
            classCount = metadata.classCount,
            annotationsWritten = metadata.annotationsWritten,
            skippedFacts = metadata.skippedFacts,
            fingerprint = fingerprint,
        )
    }

    private fun writeMetadata(path: Path, metadata: Metadata) {
        val text = buildString {
            appendLine("version=$METADATA_VERSION")
            appendLine("fingerprint=${metadata.fingerprint}")
            appendLine("classCount=${metadata.classCount}")
            appendLine("annotationsWritten=${metadata.annotationsWritten}")
            appendLine("skippedFacts=${metadata.skippedFacts}")
        }
        Files.writeString(path, text, StandardCharsets.UTF_8)
    }

    private fun readMetadata(path: Path): Metadata? {
        if (!Files.isRegularFile(path)) return null
        val values = try {
            Files.readAllLines(path, StandardCharsets.UTF_8)
                .filter { it.isNotBlank() }
                .associate { line ->
                    val separator = line.indexOf('=')
                    if (separator <= 0) return null
                    line.substring(0, separator) to line.substring(separator + 1)
                }
        } catch (_: IOException) {
            return null
        }
        if (values["version"] != METADATA_VERSION) return null
        return Metadata(
            fingerprint = values["fingerprint"] ?: return null,
            classCount = values["classCount"]?.toIntOrNull() ?: return null,
            annotationsWritten = values["annotationsWritten"]?.toIntOrNull() ?: return null,
            skippedFacts = values["skippedFacts"]?.toIntOrNull() ?: return null,
        )
    }

    private fun canonicalFact(fact: NullabilityFact): String {
        val subject = when (val s = fact.subject) {
            is Subject.JavaMethod -> "method|${lengthPrefixed(s.owner)}|${lengthPrefixed(s.name)}|${lengthPrefixed(s.descriptor)}"
            is Subject.JavaField -> "field|${lengthPrefixed(s.owner)}|${lengthPrefixed(s.name)}|${lengthPrefixed(s.descriptor)}"
            is Subject.Position -> "position|${lengthPrefixed(s.language)}|${lengthPrefixed(s.uri)}|${s.line}|${s.character}"
        }
        val element = when (val e = fact.element) {
            Element.Return -> "return"
            is Element.Parameter -> "parameter|${e.index}"
            Element.Field -> "field"
        }
        return "$subject|$element|${lengthPrefixed(fact.property)}|${fact.value.name}"
    }

    private fun lengthPrefixed(value: String): String = "${value.length}:$value"

    private fun sha256File(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Directory(dir: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val files = Files.walk(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .map { dir.relativize(it).toString().replace('\\', '/') to it }
                .sorted(Comparator.comparing({ it.first }, Comparator.naturalOrder()))
                .toList()
        }
        for ((relative, file) in files) {
            val relativeBytes = relative.toByteArray(StandardCharsets.UTF_8)
            digest.update(lengthPrefixed(relative).toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
            digest.update(sha256File(file).toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
            if (relativeBytes.isEmpty()) digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private companion object {
        const val SOURCE_JAR = "jar"
        const val SOURCE_DIR = "dir"
        const val SOURCE_AAR = "aar"
        const val JAR_OUTPUT = "overlay.jar"
        const val AAR_OUTPUT = "overlay.aar"
        const val DIR_OUTPUT = "classes"
        const val METADATA_FILE = "metadata.txt"
        const val METADATA_VERSION = "1"
        const val STALE_TEMP_MAX_AGE_MILLIS = 24L * 60L * 60L * 1000L
        val ANNOTATION_FORMAT = listOf(
            "xlint-nullability-overlay",
            NullabilityOverlayBuilder.BUILDER_VERSION,
            NullabilityOverlayBuilder.JSPECIFY_NULLABLE,
            NullabilityOverlayBuilder.JSPECIFY_NONNULL,
        ).joinToString("|")
    }
}
