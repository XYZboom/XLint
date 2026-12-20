package io.github.xyzboom.xlint.gradle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import com.google.gson.GsonBuilder
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NullAwaySourceCacheTest {
    @TempDir
    lateinit var tempDir: Path

    private val snapshot = """
        {"protocolVersion":"0.1","facts":[
          {"subject":{"language":"java","kind":"method","owner":"com/example/Lib","name":"value","descriptor":"()Ljava/lang/String;"},
           "element":{"kind":"return"},"property":"nullability","value":"nonNull"}
        ]}
    """.trimIndent()
    private val fingerprint = NullAwaySourceCacheFingerprint(
        protocolVersion = "0.1",
        nullAwayVersion = "nullaway",
        annotatorVersion = "annotator",
        errorProneVersion = "errorprone",
        jdkVersion = "17",
        configFingerprint = "cfg",
    ).canonicalString()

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
        assertTrue(Files.isRegularFile(cache.metadataPath(identity, fingerprint)))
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
    fun `keeps sibling module fingerprints side by side`() {
        val cache = NullAwaySourceCache(tempDir.resolve("cache"))
        val identity = NullAwaySourceCacheIdentity("local:/repo:commit-1", "local-git", "/repo", "commit-1")
        cache.store(identity, fingerprint, snapshot)
        val updated = snapshot.replace("nonNull", "nullable")
        val otherFingerprint = fingerprint + "-new"
        val stored = cache.store(identity, otherFingerprint, updated)
        assertEquals(cache.snapshotPath(identity, fingerprint), cache.lookup(identity, fingerprint))
        assertEquals(stored, cache.lookup(identity, otherFingerprint))
        assertEquals(snapshot, Files.readString(cache.lookup(identity, fingerprint)!!))
        assertEquals(updated, Files.readString(stored))
        assertNotEquals(
            cache.entryDir(identity, fingerprint),
            cache.entryDir(identity, otherFingerprint),
        )
    }

    @Test
    fun `reads legacy repo-level cache entries without deleting them`() {
        val cache = NullAwaySourceCache(tempDir.resolve("cache"))
        val identity = NullAwaySourceCacheIdentity("local:/repo:commit-1", "local-git", "/repo", "commit-1")
        val legacyDir = cache.root.resolve(NullAwaySourceCache.sha256Hex(identity.cacheKey))
        Files.createDirectories(legacyDir)
        Files.writeString(legacyDir.resolve(NullAwaySourceCache.SNAPSHOT_FILE), snapshot)
        val metadata = GsonBuilder().create().toJson(
            mapOf(
                "cacheKey" to identity.cacheKey,
                "sourceKind" to identity.sourceKind,
                "source" to identity.source,
                "commit" to identity.commit,
                "fingerprint" to fingerprint,
                "snapshotSha256" to NullAwaySourceCache.sha256Hex(snapshot),
            )
        )
        Files.writeString(legacyDir.resolve(NullAwaySourceCache.METADATA_FILE), metadata)

        val hit = cache.lookup(identity, fingerprint)
        assertEquals(legacyDir.resolve(NullAwaySourceCache.SNAPSHOT_FILE), hit)

        val otherFingerprint = fingerprint + "-new"
        val stored = cache.store(identity, otherFingerprint, snapshot.replace("nonNull", "nullable"))
        assertTrue(Files.isRegularFile(legacyDir.resolve(NullAwaySourceCache.SNAPSHOT_FILE)))
        assertEquals(legacyDir.resolve(NullAwaySourceCache.SNAPSHOT_FILE), cache.lookup(identity, fingerprint))
        assertEquals(stored, cache.lookup(identity, otherFingerprint))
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
    fun `snapshot converter fingerprint ignores unrelated tool classpath entries and paths`() {
        val firstDir = Files.createDirectories(tempDir.resolve("first"))
        val secondDir = Files.createDirectories(tempDir.resolve("second-with-longer-name"))
        val converterEntry = "com/github/tnoalex/runner/NullAwayAnnotatorSnapshotConverter.class"
        val nestedEntry = "com/github/tnoalex/runner/NullAwayAnnotatorSnapshotConverter\$Fact.class"
        val firstJar = firstDir.resolve("xlint-runner.jar")
        jar(
            firstJar,
            mapOf(
                converterEntry to "converter-v1",
                nestedEntry to "fact-v1",
            ),
        )
        val secondJar = secondDir.resolve("xlint-runner-with-extra-entries.jar")
        jar(
            secondJar,
            mapOf(
                converterEntry to "converter-v1",
                nestedEntry to "fact-v1",
                "io/github/xyzboom/xlint/analysis/JavaSubjectsKt.class" to "analysis-code-changed",
                "extra/Unrelated.class" to "unrelated",
            ),
        )
        val firstFingerprint = NullAwaySnapshotConverterFingerprint.compute(listOf(firstJar.toFile()))
        assertEquals(
            firstFingerprint,
            NullAwaySnapshotConverterFingerprint.compute(listOf(secondJar.toFile())),
        )

        val changedConverterJar = firstDir.resolve("xlint-runner-changed.jar")
        jar(
            changedConverterJar,
            mapOf(
                converterEntry to "converter-v2",
                nestedEntry to "fact-v1",
            ),
        )
        assertNotEquals(
            firstFingerprint,
            NullAwaySnapshotConverterFingerprint.compute(listOf(changedConverterJar.toFile())),
        )

        val changedNestedJar = firstDir.resolve("xlint-runner-changed-nested.jar")
        jar(
            changedNestedJar,
            mapOf(
                converterEntry to "converter-v1",
                nestedEntry to "fact-v2",
            ),
        )
        assertNotEquals(
            firstFingerprint,
            NullAwaySnapshotConverterFingerprint.compute(listOf(changedNestedJar.toFile())),
        )
    }

    @Test
    fun `fingerprint canonical string has six ordered fields`() {
        assertEquals(
            "0.1\u0000nullaway\u0000annotator\u0000errorprone\u000017\u0000cfg",
            fingerprint,
        )
    }

    @Test
    fun `snapshot converter fingerprint supports class directories and first-wins duplicate classes`() {
        val dirEntries = Files.createDirectories(
            tempDir.resolve("classes/com/github/tnoalex/runner")
        )
        val converterFile = dirEntries.resolve("NullAwayAnnotatorSnapshotConverter.class")
        Files.writeString(converterFile, "converter-v1")
        val dirFingerprint = NullAwaySnapshotConverterFingerprint.compute(listOf(tempDir.resolve("classes").toFile()))

        val firstJar = tempDir.resolve("first.jar")
        jar(
            firstJar,
            mapOf(
                "com/github/tnoalex/runner/NullAwayAnnotatorSnapshotConverter.class" to "converter-v1",
            ),
        )
        assertEquals(
            NullAwaySnapshotConverterFingerprint.compute(listOf(firstJar.toFile())),
            dirFingerprint,
        )

        val secondJar = tempDir.resolve("second.jar")
        jar(
            secondJar,
            mapOf(
                "com/github/tnoalex/runner/NullAwayAnnotatorSnapshotConverter.class" to "converter-v2",
            ),
        )
        assertEquals(
            NullAwaySnapshotConverterFingerprint.compute(listOf(firstJar.toFile(), secondJar.toFile())),
            NullAwaySnapshotConverterFingerprint.compute(listOf(firstJar.toFile())),
        )
        assertNotEquals(
            dirFingerprint,
            NullAwaySnapshotConverterFingerprint.compute(listOf(secondJar.toFile())),
        )

        Files.writeString(converterFile, "converter-v2")
        assertNotEquals(
            dirFingerprint,
            NullAwaySnapshotConverterFingerprint.compute(listOf(tempDir.resolve("classes").toFile())),
        )
    }

    @Test
    fun `project fingerprint has six fields and ignores unrelated tool classpath entries`() {
        val projectDir = Files.createDirectories(tempDir.resolve("project"))
        val project = org.gradle.testfixtures.ProjectBuilder.builder()
            .withProjectDir(projectDir.toFile())
            .build()
        val extension = project.objects.newInstance(XLintNullAwayAnnotatorExtension::class.java)
        extension.buildCommand.set("./gradlew compileJava")

        val firstDir = Files.createDirectories(tempDir.resolve("tool-a"))
        val secondDir = Files.createDirectories(tempDir.resolve("tool-b-longer-dir"))
        val converterEntry = "com/github/tnoalex/runner/NullAwayAnnotatorSnapshotConverter.class"
        val firstJar = firstDir.resolve("runner.jar")
        jar(firstJar, mapOf(converterEntry to "converter-v1"))
        val secondJar = secondDir.resolve("runner-with-extra.jar")
        jar(
            secondJar,
            mapOf(
                converterEntry to "converter-v1",
                "io/github/xyzboom/xlint/analysis/JavaSubjectsKt.class" to "unrelated-analysis-code",
            ),
        )
        val first = NullAwaySourceCacheFingerprints.forProject(
            extension = extension,
            projectPathFromRoot = "app",
            annotatorClasspath = emptyList(),
            toolClasspath = listOf(firstJar.toFile()),
        )
        val second = NullAwaySourceCacheFingerprints.forProject(
            extension = extension,
            projectPathFromRoot = "app",
            annotatorClasspath = emptyList(),
            toolClasspath = listOf(secondJar.toFile()),
        )
        assertEquals(6, first.split("\u0000").size)
        assertEquals(first, second)

        val changedJar = firstDir.resolve("runner-changed.jar")
        jar(changedJar, mapOf(converterEntry to "converter-v2"))
        val changed = NullAwaySourceCacheFingerprints.forProject(
            extension = extension,
            projectPathFromRoot = "app",
            annotatorClasspath = emptyList(),
            toolClasspath = listOf(changedJar.toFile()),
        )
        assertNotEquals(first, changed)
    }

    @Test
    fun `project fingerprint changes when annotator classpath content changes`() {
        val projectDir = Files.createDirectories(tempDir.resolve("project-annotator-change"))
        val project = org.gradle.testfixtures.ProjectBuilder.builder()
            .withProjectDir(projectDir.toFile())
            .build()
        val extension = project.objects.newInstance(XLintNullAwayAnnotatorExtension::class.java)
        extension.buildCommand.set("./gradlew compileJava")

        val toolDir = Files.createDirectories(tempDir.resolve("tool-annotator"))
        val toolJar = toolDir.resolve("runner.jar")
        jar(
            toolJar,
            mapOf("com/github/tnoalex/runner/NullAwayAnnotatorSnapshotConverter.class" to "converter-v1"),
        )
        val annotatorJar = Files.createDirectories(tempDir.resolve("annotator")).resolve("annotator-core-1.3.19.jar")
        Files.write(annotatorJar, "aaaa".toByteArray())
        val first = NullAwaySourceCacheFingerprints.forProject(
            extension = extension,
            projectPathFromRoot = "app",
            annotatorClasspath = listOf(annotatorJar.toFile()),
            toolClasspath = listOf(toolJar.toFile()),
        )
        Files.write(annotatorJar, "bbbb".toByteArray())
        val second = NullAwaySourceCacheFingerprints.forProject(
            extension = extension,
            projectPathFromRoot = "app",
            annotatorClasspath = listOf(annotatorJar.toFile()),
            toolClasspath = listOf(toolJar.toFile()),
        )
        assertNotEquals(first, second)
    }

    @Test
    fun `project fingerprint skips converter digest when cache is disabled`() {
        val projectDir = Files.createDirectories(tempDir.resolve("project-cache-disabled"))
        val project = org.gradle.testfixtures.ProjectBuilder.builder()
            .withProjectDir(projectDir.toFile())
            .build()
        val extension = project.objects.newInstance(XLintNullAwayAnnotatorExtension::class.java)
        extension.buildCommand.set("./gradlew compileJava")
        extension.useCache.set(false)
        val fingerprint = NullAwaySourceCacheFingerprints.forProject(
            extension = extension,
            projectPathFromRoot = "app",
            annotatorClasspath = emptyList(),
            toolClasspath = emptyList(),
        )
        assertEquals(6, fingerprint.split("\u0000").size)
    }

    private fun jar(path: Path, entries: Map<String, String>) {
        ZipOutputStream(Files.newOutputStream(path)).use { zip ->
            for ((name, content) in entries.toSortedMap()) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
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
