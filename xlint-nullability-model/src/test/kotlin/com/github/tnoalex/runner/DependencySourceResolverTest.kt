package com.github.tnoalex.runner

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DependencySourceResolverTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `resolves local git sources and rejects dirty worktrees`() {
        val repo = initGitRepo(tempDir.resolve("local-lib"))
        val identity = DependencySourceResolver.resolveLocalGit(repo)
        assertEquals(repo.toAbsolutePath().normalize(), identity.path)
        assertEquals(git(listOf("rev-parse", "HEAD"), repo).trim(), identity.commit)
        assertTrue(identity.cacheKey.startsWith("local:"))
        assertTrue(identity.cacheKey.endsWith(":${identity.commit}"))

        Files.writeString(repo.resolve("dirty.txt"), "uncommitted")
        assertFalse(DependencySourceResolver.isGitWorkTreeClean(repo))
        assertThrows<IllegalArgumentException> {
            DependencySourceResolver.resolveLocalGit(repo)
        }
    }

    @Test
    fun `resolves a remote ref to an immutable commit sha`() {
        val repo = initGitRepo(tempDir.resolve("remote-lib"))
        val expected = git(listOf("rev-parse", "HEAD"), repo).trim()
        val url = repo.toUri().toString()
        val identity = DependencySourceResolver.resolveRemoteGit(url, "HEAD")
        assertEquals(expected, identity.commit)
        assertEquals("remote:${url.trimEnd('/')}:$expected", identity.cacheKey)
    }

    @Test
    fun `downloads and unpacks a maven source jar from a file repository`() {
        val repoRoot = tempDir.resolve("m2")
        val sourceJar = repoRoot.resolve("org/example/lib/1.2.3/lib-1.2.3-sources.jar")
        createZip(
            sourceJar,
            mapOf(
                "org/example/Lib.java" to "package org.example; class Lib {}",
                "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n",
            ),
        )
        val target = tempDir.resolve("downloaded.jar")
        DependencySourceResolver.downloadMavenSourceJar(
            "org.example",
            "lib",
            "1.2.3",
            repoRoot.toUri().toString(),
            target,
        )
        assertEquals(
            DependencySourceSnapshotCache.sha256Hex(sourceJar),
            DependencySourceSnapshotCache.sha256Hex(target),
        )
        val identity = DependencySourceResolver.mavenSourceIdentity("org.example", "lib", "1.2.3", target)
        assertTrue(identity.cacheKey.startsWith("maven:org.example:lib:1.2.3:sources:"))
        assertTrue(identity.cacheKey.endsWith(DependencySourceSnapshotCache.sha256Hex(target)))

        val unpacked = tempDir.resolve("src")
        DependencySourceResolver.unpackSourceJar(target, unpacked)
        assertTrue(Files.isRegularFile(unpacked.resolve("org/example/Lib.java")))
    }

    @Test
    fun `rejects source jar entries that escape the target directory`() {
        val jar = tempDir.resolve("evil-sources.jar")
        createZip(jar, mapOf("../escape.java" to "class Escape {}"))
        val unpacked = tempDir.resolve("out")
        assertThrows<IllegalArgumentException> {
            DependencySourceResolver.unpackSourceJar(jar, unpacked)
        }
        assertFalse(Files.exists(tempDir.resolve("escape.java")))
    }

    private fun initGitRepo(dir: Path): Path {
        Files.createDirectories(dir)
        git(listOf("init", "-q"), dir)
        git(listOf("config", "user.email", "test@example.com"), dir)
        git(listOf("config", "user.name", "Test"), dir)
        Files.writeString(dir.resolve("Lib.java"), "class Lib {}")
        git(listOf("add", "Lib.java"), dir)
        git(listOf("commit", "-q", "-m", "initial"), dir)
        return dir
    }

    private fun git(args: List<String>, dir: Path): String {
        val process = ProcessBuilder(listOf("git") + args)
            .directory(dir.toFile())
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        val exit = process.waitFor()
        check(exit == 0) { "git ${args.joinToString(" ")} failed ($exit): $output" }
        return output
    }

    private fun createZip(path: Path, entries: Map<String, String>) {
        Files.createDirectories(path.parent)
        ZipOutputStream(Files.newOutputStream(path)).use { output ->
            for ((name, content) in entries) {
                output.putNextEntry(ZipEntry(name))
                output.write(content.toByteArray(Charsets.UTF_8))
                output.closeEntry()
            }
        }
    }
}
