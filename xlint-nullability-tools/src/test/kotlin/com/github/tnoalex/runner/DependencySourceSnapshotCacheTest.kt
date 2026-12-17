package com.github.tnoalex.runner

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class DependencySourceSnapshotCacheTest {
    @TempDir
    lateinit var tempDir: Path

    private val snapshot = """
        {
          "protocolVersion": "0.1",
          "facts": [
            {
              "subject": {
                "language": "java",
                "kind": "method",
                "owner": "com/example/Lib",
                "name": "value",
                "descriptor": "()Ljava/lang/String;"
              },
              "element": {"kind": "return"},
              "property": "nullability",
              "value": "nonNull"
            }
          ]
        }
    """.trimIndent()

    private val fingerprint = SourceAnalysisFingerprint(
        protocolVersion = "0.1",
        nullAwayVersion = "0.10.10",
        annotatorVersion = "1.3.15",
        errorProneVersion = "2.27.0",
        jdkVersion = "17.0.18",
        configFingerprint = "cfg-1",
        classpathFingerprint = "cp-1",
    )

    @Test
    fun `normalizes source identities into stable cache keys`() {
        val local = LocalGitIdentity(Path.of("/tmp/project/../project"), " abc123 ")
        assertEquals("local:/tmp/project:abc123", local.cacheKey)

        val remote = RemoteGitIdentity(
            "https://user:secret@GitHub.com/org/repo.git/",
            "deadbeef",
        )
        assertEquals("remote:https://github.com/org/repo:deadbeef", remote.cacheKey)
        assertTrue(!remote.cacheKey.contains("secret"))

        val maven = MavenSourceJarIdentity(
            "org.example",
            "lib",
            "1.2.3",
            "a".repeat(64),
        )
        assertEquals("maven:org.example:lib:1.2.3:sources:${"a".repeat(64)}", maven.cacheKey)
    }

    @Test
    fun `stores and reloads a cached snapshot atomically by identity and fingerprint`() {
        val cache = DependencySourceSnapshotCache(tempDir.resolve("cache"))
        val identity = LocalGitIdentity(tempDir.resolve("repo"), "commit-1")

        assertNull(cache.lookup(identity, fingerprint))

        val stored = cache.store(identity, fingerprint, snapshot)
        assertTrue(Files.isRegularFile(stored))
        assertEquals(stored, cache.lookup(identity, fingerprint))
        assertTrue(Files.isRegularFile(cache.metadataPath(identity)))

        val hit = cache.lookup(identity, fingerprint)
        assertNotNull(hit)
        assertEquals(snapshot, Files.readString(hit!!))
        assertNull(
            cache.lookup(
                identity,
                fingerprint.copy(annotatorVersion = "9.9.9"),
            ),
            "a different analyzer fingerprint must miss",
        )
        assertNull(
            cache.lookup(LocalGitIdentity(tempDir.resolve("repo"), "commit-2"), fingerprint),
            "a different source commit must miss",
        )
    }

    @Test
    fun `treats corrupt metadata or snapshot content as a cache miss`() {
        val cache = DependencySourceSnapshotCache(tempDir.resolve("cache"))
        val identity = MavenSourceJarIdentity("g", "a", "1", "b".repeat(64))
        val stored = cache.store(identity, fingerprint, snapshot)

        Files.writeString(stored, "not json")
        assertNull(cache.lookup(identity, fingerprint))

        val identity2 = MavenSourceJarIdentity("g", "a", "2", "c".repeat(64))
        val stored2 = cache.store(identity2, fingerprint, snapshot)
        assertNotNull(stored2)
        Files.delete(stored2)
        assertNull(cache.lookup(identity2, fingerprint))

        val identity3 = MavenSourceJarIdentity("g", "a", "3", "d".repeat(64))
        cache.store(identity3, fingerprint, snapshot)
        Files.writeString(cache.metadataPath(identity3), "{broken")
        assertNull(cache.lookup(identity3, fingerprint))
    }

    @Test
    fun `rejects invalid snapshots and invalid identities`() {
        val cache = DependencySourceSnapshotCache(tempDir.resolve("cache"))
        val identity = RemoteGitIdentity("https://example.com/org/repo.git", "abc")
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            cache.store(identity, fingerprint, """{"protocolVersion":"9.9","facts":[]}""")
        }
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            MavenSourceJarIdentity("g", "a", "1", "not-a-sha")
        }
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            MavenSourceJarIdentity(" ", "a", "1", "a".repeat(64))
        }
    }

    @Test
    fun `two stores of the same entry converge on one valid snapshot`() {
        val cache = DependencySourceSnapshotCache(tempDir.resolve("cache"))
        val identity = LocalGitIdentity(tempDir.resolve("repo"), "commit-1")
        val first = cache.store(identity, fingerprint, snapshot)
        val second = cache.store(identity, fingerprint, snapshot)
        assertEquals(first, second)
        assertTrue(Files.list(cache.entryDir(identity)).use { it.count() } >= 2)
    }
}
