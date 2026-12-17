package com.github.tnoalex.runner

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.zip.ZipFile

/**
 * Resolves dependency source locations into immutable cache identities and
 * materializes their source payloads in disposable directories.
 */
object DependencySourceResolver {
    fun resolveLocalGit(path: Path): LocalGitIdentity {
        val root = path.toAbsolutePath().normalize()
        require(Files.isDirectory(root)) { "Local git source directory does not exist: $root" }
        require(isGitWorkTreeClean(root)) {
            "Local git source worktree must be clean (commit or stash changes first): $root"
        }
        val commit = git(listOf("rev-parse", "HEAD"), root).trim()
        require(commit.isNotEmpty()) { "Unable to resolve git HEAD for local source: $root" }
        return LocalGitIdentity(root, commit)
    }

    fun isGitWorkTreeClean(path: Path): Boolean {
        val status = git(listOf("status", "--porcelain", "--untracked-files=all"), path)
        return status.isBlank()
    }

    fun resolveRemoteGit(url: String, ref: String): RemoteGitIdentity {
        val normalizedUrl = DependencySourceSnapshotCache.normalizeRemoteGitUrl(url)
        val requestedRef = ref.trim()
        require(requestedRef.isNotEmpty()) { "Remote git ref must not be blank" }
        if (Regex("[0-9a-fA-F]{40}").matches(requestedRef)) {
            return RemoteGitIdentity(normalizedUrl, requestedRef.lowercase())
        }
        val output = git(listOf("ls-remote", normalizedUrl, requestedRef), null)
        val commit = output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { it.substringBefore('\t') }
            .firstOrNull()
        require(!commit.isNullOrEmpty()) {
            "Unable to resolve remote git ref '$ref' at $url"
        }
        require(Regex("[0-9a-fA-F]{40}").matches(commit)) {
            "Remote git ref '$ref' did not resolve to a commit SHA"
        }
        return RemoteGitIdentity(normalizedUrl, commit.lowercase())
    }

    fun mavenSourceIdentity(
        group: String,
        artifact: String,
        version: String,
        sourceJar: Path,
    ): MavenSourceJarIdentity {
        require(Files.isRegularFile(sourceJar)) { "Maven source JAR does not exist: $sourceJar" }
        return MavenSourceJarIdentity(
            group = group,
            artifact = artifact,
            version = version,
            sha256 = DependencySourceSnapshotCache.sha256Hex(sourceJar),
        )
    }

    /**
     * Downloads (or copies from a file:// repository) a Maven `-sources.jar`
     * into [target] atomically. No credentials are included in the identity.
     */
    fun downloadMavenSourceJar(
        group: String,
        artifact: String,
        version: String,
        repositoryBaseUrl: String = "https://repo1.maven.org/maven2",
        target: Path,
    ): Path {
        require(group.isNotBlank() && artifact.isNotBlank() && version.isNotBlank()) {
            "Maven coordinates must include group, artifact and version"
        }
        val relative = buildString {
            append(group.trim().replace('.', '/'))
            append('/')
            append(artifact.trim())
            append('/')
            append(version.trim())
            append('/')
            append(artifact.trim())
            append('-')
            append(version.trim())
            append("-sources.jar")
        }
        val base = repositoryBaseUrl.trimEnd('/')
        val url = "$base/$relative"
        val uri = URI.create(url)
        Files.createDirectories(target.parent ?: target)
        val temp = Files.createTempFile(target.parent ?: target, ".source-", ".jar.tmp")
        try {
            when (uri.scheme?.lowercase()) {
                "file" -> Files.copy(Path.of(uri), temp, StandardCopyOption.REPLACE_EXISTING)
                "http", "https" -> {
                    val client = HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .connectTimeout(Duration.ofSeconds(30))
                        .build()
                    val request = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofMinutes(5))
                        .GET()
                        .build()
                    val response = client.send(request, HttpResponse.BodyHandlers.ofFile(temp))
                    if (response.statusCode() !in 200..299) {
                        throw IOException("Failed to download $url: HTTP ${response.statusCode()}")
                    }
                }
                else -> throw IllegalArgumentException("Unsupported Maven repository URL scheme: $uri")
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            return target
        } catch (e: Exception) {
            Files.deleteIfExists(temp)
            throw if (e is IOException) e else IOException("Failed to download Maven source JAR $url", e)
        }
    }

    /**
     * Unpacks a source JAR into [targetDir], rejecting entries that would escape
     * the directory or use absolute paths.
     */
    fun unpackSourceJar(sourceJar: Path, targetDir: Path) {
        require(Files.isRegularFile(sourceJar)) { "Maven source JAR does not exist: $sourceJar" }
        val root = targetDir.toAbsolutePath().normalize()
        Files.createDirectories(root)
        ZipFile(sourceJar.toFile()).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val entryPath = root.resolve(entry.name).normalize()
                require(entryPath.startsWith(root)) {
                    "Source JAR entry escapes target directory: ${entry.name}"
                }
                if (entry.isDirectory) {
                    Files.createDirectories(entryPath)
                } else {
                    Files.createDirectories(entryPath.parent ?: root)
                    zip.getInputStream(entry).use { input ->
                        Files.copy(input, entryPath, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            }
        }
    }

    private fun git(args: List<String>, directory: Path?): String {
        val command = listOf("git") + args
        val builder = ProcessBuilder(command).redirectErrorStream(true)
        if (directory != null) builder.directory(directory.toFile())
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
}
