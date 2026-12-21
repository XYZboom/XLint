package io.github.xyzboom.xlint.gradle

import com.google.gson.GsonBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NullAwaySourceCacheTest {
    @TempDir
    lateinit var tempDir: Path

    private val stubBytes = "PK\u0003\u0004stub-v1".toByteArray()
    private val updatedStubBytes = "PK\u0003\u0004stub-v2".toByteArray()
    private val fingerprint = NullAwaySourceCacheFingerprint(
        cacheFormatVersion = "stub-1",
        nullAwayVersion = "nullaway",
        annotatorVersion = "annotator",
        errorProneVersion = "errorprone",
        jdkVersion = "17",
        configFingerprint = "cfg",
    ).canonicalString()

    @Test
    fun `stores and reloads stub jars by identity and fingerprint`() {
        val cache = NullAwaySourceCache(tempDir.resolve("cache"))
        val identity = NullAwaySourceCacheIdentity("local:/repo:commit-1", "local-git", "/repo", "commit-1")
        assertNull(cache.lookup(identity, fingerprint))
        val stored = cache.store(identity, fingerprint, stubBytes)
        assertEquals(stored, cache.lookup(identity, fingerprint))
        assertNull(cache.lookup(identity, fingerprint + "-changed"))
        assertNull(cache.lookup(identity.copy(cacheKey = "local:/repo:commit-2", commit = "commit-2"), fingerprint))
        assertTrue(Files.isRegularFile(cache.metadataPath(identity, fingerprint)))
    }

    @Test
    fun `rejects corrupt entries and non jar artifacts`() {
        val cache = NullAwaySourceCache(tempDir.resolve("cache"))
        val identity = NullAwaySourceCacheIdentity("remote:https://example.com/lib:abc", "remote-git", "https://example.com/lib", "abc")
        val stored = cache.store(identity, fingerprint, stubBytes)
        Files.writeString(stored, "broken")
        assertNull(cache.lookup(identity, fingerprint))
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            cache.store(identity, fingerprint, "not a jar".toByteArray())
        }
    }

    @Test
    fun `keeps sibling module fingerprints side by side`() {
        val cache = NullAwaySourceCache(tempDir.resolve("cache"))
        val identity = NullAwaySourceCacheIdentity("local:/repo:commit-1", "local-git", "/repo", "commit-1")
        cache.store(identity, fingerprint, stubBytes)
        val otherFingerprint = fingerprint + "-new"
        val stored = cache.store(identity, otherFingerprint, updatedStubBytes)
        assertEquals(cache.artifactPath(identity, fingerprint), cache.lookup(identity, fingerprint))
        assertEquals(stored, cache.lookup(identity, otherFingerprint))
        assertEquals(stubBytes.toList(), Files.readAllBytes(cache.lookup(identity, fingerprint)!!).toList())
        assertEquals(updatedStubBytes.toList(), Files.readAllBytes(stored).toList())
        assertNotEquals(cache.entryDir(identity, fingerprint), cache.entryDir(identity, otherFingerprint))
    }

    @Test
    fun `reads legacy repo-level stub cache entries without deleting them`() {
        val cache = NullAwaySourceCache(tempDir.resolve("cache"))
        val identity = NullAwaySourceCacheIdentity("local:/repo:commit-1", "local-git", "/repo", "commit-1")
        val legacyDir = cache.root.resolve(NullAwaySourceCache.sha256Hex(identity.cacheKey))
        Files.createDirectories(legacyDir)
        Files.write(legacyDir.resolve(NullAwaySourceCache.ARTIFACT_FILE), stubBytes)
        val metadata = GsonBuilder().create().toJson(
            mapOf(
                "cacheKey" to identity.cacheKey,
                "sourceKind" to identity.sourceKind,
                "source" to identity.source,
                "commit" to identity.commit,
                "fingerprint" to fingerprint,
                "artifactSha256" to NullAwaySourceCache.sha256Hex(stubBytes),
            )
        )
        Files.writeString(legacyDir.resolve(NullAwaySourceCache.METADATA_FILE), metadata)
        assertEquals(legacyDir.resolve(NullAwaySourceCache.ARTIFACT_FILE), cache.lookup(identity, fingerprint))
    }

    @Test
    fun `default cache root is under user home dot xlint`() {
        val root = NullAwaySourceCache.defaultRoot()
        val home = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize()
        assertEquals(home.resolve(".xlint").resolve("nullaway-source-models"), root)
        assertTrue(root.startsWith(home))
    }

    @Test
    fun `resolves a clean local git worktree identity`() {
        val repo = tempDir.resolve("repo")
        Files.createDirectories(repo)
        git(listOf("init", "-q"), repo)
        git(listOf("config", "user.email", "test@example.com"), repo)
        git(listOf("config", "user.name", "Test"), repo)
        Files.writeString(repo.resolve("Lib.java"), "class Lib {}")
        git(listOf("add", "Lib.java"), repo)
        git(listOf("commit", "-q", "-m", "initial"), repo)
        val identity = NullAwayLocalGitIdentity.resolve(repo)
        assertNotNull(identity)
        assertEquals("local-git", identity!!.sourceKind)
        assertEquals(git(listOf("rev-parse", "HEAD"), repo).trim(), identity.commit)
        assertTrue(identity.cacheKey.startsWith("local:") && identity.cacheKey.endsWith(":${identity.commit}"))
        Files.writeString(repo.resolve("dirty.txt"), "dirty")
        assertNull(NullAwayLocalGitIdentity.resolve(repo))
    }

    @Test
    fun `stub converter fingerprint ignores unrelated tool classpath entries and paths`() {
        val firstDir = Files.createDirectories(tempDir.resolve("first"))
        val secondDir = Files.createDirectories(tempDir.resolve("second-with-longer-name"))
        val converterEntry = "com/github/tnoalex/runner/NullAwayAnnotatorStubConverter.class"
        val nestedEntry = "com/github/tnoalex/runner/NullAwayAnnotatorStubConverter\$Fact.class"
        val firstJar = firstDir.resolve("xlint-runner.jar")
        jar(firstJar, mapOf(converterEntry to "converter-v1", nestedEntry to "fact-v1"))
        val secondJar = secondDir.resolve("xlint-runner-with-extra-entries.jar")
        jar(
            secondJar,
            mapOf(
                converterEntry to "converter-v1",
                nestedEntry to "fact-v1",
                "io/github/xyzboom/xlint/analysis/JavaSymbolsKt.class" to "analysis-code-changed",
                "extra/Unrelated.class" to "unrelated",
            ),
        )
        val firstFingerprint = NullAwayStubConverterFingerprint.compute(listOf(firstJar.toFile()))
        assertEquals(firstFingerprint, NullAwayStubConverterFingerprint.compute(listOf(secondJar.toFile())))
        val changedJar = firstDir.resolve("xlint-runner-changed.jar")
        jar(changedJar, mapOf(converterEntry to "converter-v2", nestedEntry to "fact-v1"))
        assertNotEquals(firstFingerprint, NullAwayStubConverterFingerprint.compute(listOf(changedJar.toFile())))
    }

    @Test
    fun `fingerprint canonical string has six ordered fields`() {
        assertEquals("stub-1\u0000nullaway\u0000annotator\u0000errorprone\u000017\u0000cfg", fingerprint)
    }

    private fun jar(path: Path, entries: Map<String, String>) {
        ZipOutputStream(Files.newOutputStream(path)).use { out ->
            for ((name, content) in entries) {
                val entry = ZipEntry(name)
                entry.time = 0L
                out.putNextEntry(entry)
                out.write(content.toByteArray())
                out.closeEntry()
            }
        }
    }

    private fun git(arguments: List<String>, dir: Path): String {
        val process = ProcessBuilder(listOf("git") + arguments)
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "git ${arguments.joinToString(" ")} failed: $output" }
        return output
    }
}
