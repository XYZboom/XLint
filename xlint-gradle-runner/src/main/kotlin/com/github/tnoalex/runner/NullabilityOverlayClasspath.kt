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
    )

    fun prepare(
        classpath: List<Path>,
        facts: Collection<NullabilityFact>,
        cache: NullabilityOverlayCache,
    ): Result {
        val relevantFacts = facts.filter { fact ->
            fact.property == io.github.xyzboom.xlint.analysis.NULLABILITY_PROPERTY &&
                fact.value != io.github.xyzboom.xlint.analysis.JavaNullability.UNKNOWN &&
                (fact.subject is Subject.JavaMethod || fact.subject is Subject.JavaField)
        }
        if (relevantFacts.isEmpty()) {
            return Result(classpath, 0, 0, 0)
        }
        val owners = relevantFacts.mapNotNull { fact ->
            when (val subject = fact.subject) {
                is Subject.JavaMethod -> normalizeOwner(subject.owner)
                is Subject.JavaField -> normalizeOwner(subject.owner)
                is Subject.Position -> null
            }
        }.toSet()
        var overlaid = 0
        var annotations = 0
        var hits = 0
        val result = ArrayList<Path>(classpath.size)
        for (entry in classpath) {
            val matched = matchFacts(entry, relevantFacts, owners)
            if (matched.isEmpty()) {
                result.add(entry)
                continue
            }
            try {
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
                } else {
                    result.add(cached.overlayPath)
                    overlaid++
                    annotations += cached.annotationsWritten
                    if (cached.cacheHit) hits++
                }
            } catch (e: Exception) {
                System.err.println(
                    "XLint: unable to build nullability overlay for $entry: ${e.message}"
                )
                result.add(entry)
            }
        }
        return Result(result, overlaid, annotations, hits)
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
