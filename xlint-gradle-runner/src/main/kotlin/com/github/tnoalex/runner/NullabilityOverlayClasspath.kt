package com.github.tnoalex.runner

import io.github.xyzboom.xlint.analysis.NullabilityFact
import io.github.xyzboom.xlint.analysis.NullabilitySnapshot
import io.github.xyzboom.xlint.analysis.Subject
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

/**
 * Replaces classpath entries with content-addressed annotated overlays when
 * NullAway/library-model snapshot facts match classes inside those entries.
 * Original jars/class directories are never modified and entries without any
 * matching facts stay byte-for-byte untouched in the returned classpath.
 */
object NullabilityOverlayClasspath {
    data class Result(
        val classpath: List<Path>,
        val overlaidEntries: Int,
        val annotationsWritten: Int,
        val cacheHits: Int,
        val stubJar: Path? = null,
    )

    fun prepare(
        classpath: List<Path>,
        facts: Collection<NullabilityFact>,
        cache: NullabilityOverlayCache,
        classBytesProvider: (String) -> ByteArray? = ::loadClassBytes,
    ): Result {
        val relevantFacts = facts.filter { fact ->
            fact.property == io.github.xyzboom.xlint.analysis.NULLABILITY_PROPERTY &&
                fact.value != io.github.xyzboom.xlint.analysis.JavaNullability.UNKNOWN &&
                (fact.subject is Subject.JavaMethod || fact.subject is Subject.JavaField)
        }
        val owners = relevantFacts.mapNotNull(::factOwner).toSet()
        var overlaid = 0
        var annotations = 0
        var hits = 0
        val matchedOwners = HashSet<String>()
        val result = ArrayList<Path>(classpath.size + 1)
        for (entry in classpath) {
            val matched = matchFacts(entry, relevantFacts, owners)
            matched.mapNotNullTo(matchedOwners, ::factOwner)
            val cached = when {
                Files.isDirectory(entry) -> cache.buildClassesDir(entry, matched)
                entry.fileName.toString().endsWith(".aar", ignoreCase = true) ->
                    cache.buildAar(entry, matched)
                entry.fileName.toString().endsWith(".jar", ignoreCase = true) ||
                    entry.fileName.toString().endsWith(".zip", ignoreCase = true) ->
                    cache.buildJar(entry, matched)
                else -> null
            }
            if (cached == null) {
                result.add(entry)
                continue
            }
            result.add(cached.overlayPath)
            overlaid++
            annotations += cached.annotationsWritten
            if (cached.cacheHit) hits++
        }
        val unmatched = relevantFacts.filter { factOwner(it) !in matchedOwners }
        val stub = buildStubJar(unmatched, cache, classBytesProvider)
        if (stub != null) {
            result.add(0, stub.overlayPath)
            annotations += stub.annotationsWritten
            if (stub.cacheHit) hits++
        }
        return Result(result, overlaid, annotations, hits, stub?.overlayPath)
    }

    private fun buildStubJar(
        facts: List<NullabilityFact>,
        cache: NullabilityOverlayCache,
        classBytesProvider: (String) -> ByteArray?,
    ): NullabilityOverlayCache.CachedOverlayResult? {
        if (facts.isEmpty()) return null
        val owners = facts.mapNotNull(::factOwner).distinct().sorted()
        val classes = LinkedHashMap<String, ByteArray>()
        for (owner in owners) {
            val bytes = classBytesProvider(owner) ?: continue
            classes[owner] = bytes
        }
        if (classes.isEmpty()) return null
        val includedOwners = classes.keys
        val includedFacts = facts.filter { factOwner(it) in includedOwners }
        val parent = Files.createTempDirectory("xlint-stub-source-")
        val sourceJar = parent.resolve("stub-source.jar")
        try {
            java.util.zip.ZipOutputStream(Files.newOutputStream(sourceJar)).use { out ->
                for ((owner, bytes) in classes) {
                    val entry = java.util.zip.ZipEntry("$owner.class")
                    entry.time = 0L
                    out.putNextEntry(entry)
                    out.write(bytes)
                    out.closeEntry()
                }
            }
            return cache.buildJar(sourceJar, includedFacts)
        } finally {
            Files.deleteIfExists(sourceJar)
            Files.deleteIfExists(parent)
        }
    }

    fun prepare(
        classpath: List<Path>,
        snapshot: NullabilitySnapshot,
        cache: NullabilityOverlayCache,
    ): Result = prepare(classpath, snapshot.facts, cache)

    private fun matchFacts(
        entry: Path,
        facts: Collection<NullabilityFact>,
        owners: Set<String>,
    ): List<NullabilityFact> {
        val presentOwners = when {
            Files.isDirectory(entry) -> owners.filterTo(HashSet()) { owner ->
                Files.isRegularFile(entry.resolve("$owner.class"))
            }

            Files.isRegularFile(entry) && entry.fileName.toString().endsWith(".aar", ignoreCase = true) ->
                matchingAarOwners(entry, owners)

            Files.isRegularFile(entry) &&
                (entry.fileName.toString().endsWith(".jar", ignoreCase = true) ||
                    entry.fileName.toString().endsWith(".zip", ignoreCase = true)) ->
                matchingJarOwners(entry, owners)

            else -> emptySet()
        }
        if (presentOwners.isEmpty()) return emptyList()
        return facts.filter { fact ->
            val owner = when (val subject = fact.subject) {
                is Subject.JavaMethod -> normalizeOwner(subject.owner)
                is Subject.JavaField -> normalizeOwner(subject.owner)
                is Subject.Position -> null
            }
            owner != null && owner in presentOwners
        }
    }

    private fun factOwner(fact: NullabilityFact): String? {
        return when (val subject = fact.subject) {
            is Subject.JavaMethod -> normalizeOwner(subject.owner)
            is Subject.JavaField -> normalizeOwner(subject.owner)
            is Subject.Position -> null
        }
    }

    private fun loadClassBytes(owner: String): ByteArray? {
        val path = "$owner.class"
        val loaders = listOfNotNull(
            Thread.currentThread().contextClassLoader,
            NullabilityOverlayClasspath::class.java.classLoader,
            ClassLoader.getSystemClassLoader(),
            ClassLoader.getPlatformClassLoader(),
        ).distinct()
        for (loader in loaders) {
            loader.getResourceAsStream(path)?.use { return it.readAllBytes() }
        }
        return ClassLoader.getSystemResourceAsStream(path)?.use { it.readAllBytes() }
    }

    private fun matchingJarOwners(jar: Path, owners: Set<String>): Set<String> {
        return try {
            ZipFile(jar.toFile()).use { zip ->
                owners.filterTo(HashSet()) { owner ->
                    zip.getEntry("$owner.class") != null
                }
            }
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private fun matchingAarOwners(aar: Path, owners: Set<String>): Set<String> {
        return try {
            ZipFile(aar.toFile()).use { zip ->
                val classesEntry = zip.getEntry("classes.jar") ?: return emptySet()
                val bytes = zip.getInputStream(classesEntry).use { it.readAllBytes() }
                val temp = Files.createTempFile("xlint-aar-classes", ".jar")
                try {
                    Files.write(temp, bytes)
                    matchingJarOwners(temp, owners)
                } finally {
                    Files.deleteIfExists(temp)
                }
            }
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private fun normalizeOwner(owner: String): String {
        var value = owner.trim()
        if (value.startsWith("L") && value.endsWith(";")) {
            value = value.substring(1, value.length - 1)
        }
        return value.replace('.', '/')
    }

    fun defaultCacheDir(): Path {
        val override = System.getenv("XLINT_OVERLAY_CACHE_DIR")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (override != null) return Path.of(override)
        return Path.of(System.getProperty("user.home"), ".xlint", "nullability-overlays")
    }
}
