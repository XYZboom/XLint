package com.github.tnoalex.runner

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class DependencySourceMaterializerTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `materializes a local git source into a disposable copy without build output`() {
        val repo = initRepo(tempDir.resolve("repo"))
        Files.createDirectories(repo.resolve("build"))
        Files.writeString(repo.resolve("build/output.class"), "stale")
        val identity = DependencySourceResolver.resolveLocalGit(repo)
        val target = tempDir.resolve("work")
        DependencySourceMaterializer.materializeLocalGit(identity, target)

        assertEquals("class Lib {}", Files.readString(target.resolve("Lib.java")))
        assertFalse(Files.exists(target.resolve("build")))
        assertFalse(Files.exists(target.resolve(".git")))
        assertTrue(Files.exists(repo.resolve("Lib.java")))
        assertTrue(Files.exists(repo.resolve("build/output.class")))
    }

    @Test
    fun `materializes a remote git commit at the exact resolved sha`() {
        val repo = initRepo(tempDir.resolve("remote-repo"))
        val commit = git(listOf("rev-parse", "HEAD"), repo).trim()
        Files.writeString(repo.resolve("Lib.java"), "class Lib { String second() { return null; } }")
        git(listOf("add", "Lib.java"), repo)
        git(listOf("commit", "-q", "-m", "second"), repo)
        val secondCommit = git(listOf("rev-parse", "HEAD"), repo).trim()

        val identity = DependencySourceResolver.resolveRemoteGit(repo.toUri().toString(), commit)
        assertEquals(commit, identity.commit)
        val target = tempDir.resolve("remote-work")
        DependencySourceMaterializer.materializeRemoteGit(identity, target)
        assertEquals("class Lib {}", Files.readString(target.resolve("Lib.java")))
        assertFalse(Files.exists(target.resolve(".git")))
        assertEquals(secondCommit, git(listOf("rev-parse", "HEAD"), repo).trim())
    }

    @Test
    fun `materializes an unpacked maven source jar`() {
        val jar = tempDir.resolve("lib-sources.jar")
        java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { out ->
            out.putNextEntry(java.util.zip.ZipEntry("org/example/Lib.java"))
            out.write("package org.example; class Lib {}".toByteArray())
            out.closeEntry()
        }
        val target = tempDir.resolve("maven-work")
        DependencySourceMaterializer.materializeMavenSourceJar(jar, target)
        assertTrue(Files.isRegularFile(target.resolve("org/example/Lib.java")))
    }

    private fun initRepo(dir: Path): Path {
        Files.createDirectories(dir)
        git(listOf("init", "-q"), dir)
        git(listOf("config", "user.email", "test@example.com"), dir)
        git(listOf("config", "user.name", "Test"), dir)
        Files.writeString(dir.resolve("Lib.java"), "class Lib {}")
        Files.writeString(dir.resolve(".gitignore"), "build/\n")
        git(listOf("add", "Lib.java", ".gitignore"), dir)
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
}
