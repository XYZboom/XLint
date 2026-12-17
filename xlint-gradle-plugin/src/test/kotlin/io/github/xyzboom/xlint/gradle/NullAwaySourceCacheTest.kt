package io.github.xyzboom.xlint.gradle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class NullAwaySourceCacheTest {
    @TempDir
    lateinit var tempDir: Path

    private val snapshot = """
        {"protocolVersion":"0.1","facts":[
          {"subject":{"language":"java","kind":"method","owner":"com/example/Lib","name":"value","descriptor":"()Ljava/lang/String;"},
           "element":{"kind":"return"},"property":"nullability","value":"nonNull"}
        ]}
    """.trimIndent()
    private val fingerprint = "0.1\u0000nullaway\u0000annotator\u0000errorprone\u000017\u0000cfg\u0000cp"

    @Test
    fun `stores and reloads snapshots by identity and fingerprint`() {
        val cache = NullAwaySourceCache(tempDir.resolve("cache"))
        val identity = NullAwaySourceCacheIdentity(
            cacheKey = "local:/repo:commit-1",
            sourceKind = "local-git",
            source = "/repo",
            commit = "commit-1",
        )
        assertNull(cache.lookup(identity, fingerprint))
        val stored = cache.store(identity, fingerprint, snapshot)
        assertEquals(stored, cache.lookup(identity, fingerprint))
        assertNull(cache.lookup(identity, fingerprint + "-changed"))
        assertNull(
            cache.lookup(identity.copy(cacheKey = "local:/repo:commit-2", commit = "commit-2"), fingerprint),
        )
        assertTrue(Files.isRegularFile(cache.metadataPath(identity)))
    }

    @Test
    fun `rejects corrupt entries and invalid snapshots`() {
        val cache = NullAwaySourceCache(tempDir.resolve("cache"))
        val identity = NullAwaySourceCacheIdentity("remote:https://example.com/lib:abc", "remote-git", "https://example.com/lib", "abc")
        val stored = cache.store(identity, fingerprint, snapshot)
        Files.writeString(stored, "broken")
        assertNull(cache.lookup(identity, fingerprint))
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            cache.store(identity, fingerprint, """{"protocolVersion":"0.1"}""")
        }
    }

    @Test
    fun `replaces a stale fingerprint entry without failing the store`() {
        val cache = NullAwaySourceCache(tempDir.resolve("cache"))
        val identity = NullAwaySourceCacheIdentity("local:/repo:commit-1", "local-git", "/repo", "commit-1")
        cache.store(identity, fingerprint, snapshot)
        val updated = snapshot.replace("nonNull", "nullable")
        val stored = cache.store(identity, fingerprint + "-new", updated)
        assertNull(cache.lookup(identity, fingerprint))
        assertEquals(stored, cache.lookup(identity, fingerprint + "-new"))
        assertEquals(updated, Files.readString(stored))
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

    private fun git(args: List<String>, dir: Path): String {
        val process = ProcessBuilder(listOf("git") + args)
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        check(process.waitFor() == 0) { "git failed: $output" }
        return output
    }
}
