package com.github.tnoalex.runner

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Materializes dependency sources into disposable directories for
 * NullAwayAnnotator analysis. Original local source trees are never mutated.
 */
object DependencySourceMaterializer {
    fun materializeLocalGit(identity: LocalGitIdentity, targetDir: Path) {
        val sourceRoot = identity.path.toAbsolutePath().normalize()
        require(Files.isDirectory(sourceRoot)) {
            "Local git source directory does not exist: $sourceRoot"
        }
        require(DependencySourceResolver.isGitWorkTreeClean(sourceRoot)) {
            "Local git source worktree must be clean: $sourceRoot"
        }
        val currentCommit = git(listOf("rev-parse", "HEAD"), sourceRoot).trim()
        require(currentCommit == identity.commit) {
            "Local git source commit changed: expected ${identity.commit}, found $currentCommit"
        }
        copySourceTree(sourceRoot, targetDir)
    }

    fun materializeRemoteGit(identity: RemoteGitIdentity, targetDir: Path) {
        val url = DependencySourceSnapshotCache.normalizeRemoteGitUrl(identity.url)
        require(Regex("[0-9a-fA-F]{40}").matches(identity.commit)) {
            "Remote git identity must use a resolved commit SHA"
        }
        deleteRecursively(targetDir)
        Files.createDirectories(targetDir)
        git(listOf("init", "-q"), targetDir)
        git(listOf("remote", "add", "origin", url), targetDir)
        git(listOf("fetch", "--depth", "1", "origin", identity.commit), targetDir)
        git(listOf("checkout", "-q", "FETCH_HEAD"), targetDir)
        // Keep the checkout non-git so analysis tools cannot accidentally
        // write repository state back into the work directory.
        deleteRecursively(targetDir.resolve(".git"))
    }

    fun materializeMavenSourceJar(sourceJar: Path, targetDir: Path) {
        deleteRecursively(targetDir)
        DependencySourceResolver.unpackSourceJar(sourceJar, targetDir)
    }

    private fun copySourceTree(source: Path, target: Path) {
        deleteRecursively(target)
        Files.createDirectories(target)
        val root = source.toAbsolutePath().normalize()
        Files.walk(root).use { stream ->
            stream.forEach { path ->
                val relative = root.relativize(path)
                if (relative.any { it.toString() in EXCLUDED_DIRECTORIES }) return@forEach
                val destination = target.resolve(relative.toString())
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination)
                } else if (Files.isRegularFile(path)) {
                    Files.createDirectories(destination.parent ?: target)
                    Files.copy(
                        path,
                        destination,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.COPY_ATTRIBUTES,
                    )
                }
            }
        }
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    private fun git(args: List<String>, directory: Path): String {
        val builder = ProcessBuilder(listOf("git") + args)
            .directory(directory.toFile())
            .redirectErrorStream(true)
        val process = try {
            builder.start()
        } catch (e: IOException) {
            throw IOException("Unable to run git: ${e.message}", e)
        }
        val output = process.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        val exit = process.waitFor()
        if (exit != 0) {
            throw IOException("git ${args.joinToString(" ")} failed ($exit): ${output.trim()}")
        }
        return output
    }

    private val EXCLUDED_DIRECTORIES = setOf(".git", ".gradle", ".kotlin", ".idea", "build")
}
