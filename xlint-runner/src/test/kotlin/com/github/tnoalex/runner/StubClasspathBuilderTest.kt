package com.github.tnoalex.runner

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class StubClasspathBuilderTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `replaces every dependency entry with annotated stub`() {
        val plain = jar(tempDir.resolve("dep.jar"), "dep/Lib", "plain".toByteArray())
        val annotated = jar(tempDir.resolve("dep-stub.jar"), "dep/Lib", "annotated".toByteArray())
        val cache = tempDir.resolve("cache")
        val result = StubClasspathBuilder.prepare(listOf(plain), listOf(annotated), cache)
        assertEquals(1, result.stubbedEntries)
        assertEquals(1, result.annotatedClasses)
        val stubbedJar = result.classpath.single()
        assertTrue(stubbedJar != plain)
        assertEquals("annotated", classBytes(stubbedJar, "dep/Lib").decodeToString())
        val second = StubClasspathBuilder.prepare(listOf(plain), listOf(annotated), cache)
        assertEquals(1, second.cacheHits)
    }

    @Test
    fun `annotated SDK owners present in classpath are also emitted into sdk stub jar`() {
        val plain = jar(tempDir.resolve("android-like.jar"), "java/net/URI", "plain".toByteArray())
        val annotated = jar(tempDir.resolve("jdk-stub.jar"), "java/net/URI", "annotated".toByteArray())
        val result = StubClasspathBuilder.prepare(listOf(plain), listOf(annotated), tempDir.resolve("cache"))
        assertNotNull(result.sdkStubJar)
        assertEquals("annotated", classBytes(result.sdkStubJar!!, "java/net/URI").decodeToString())
        assertEquals("annotated", classBytes(result.classpath.single(), "java/net/URI").decodeToString())
    }

    @Test
    fun `analysis stub origin overrides library-model stub origin`() {
        val model = jarWithOrigin(
            tempDir.resolve("library-models-stub.jar"),
            "dep/Lib",
            "model".toByteArray(),
            StubOrigin.LIBRARY_MODEL,
        )
        val analysis = jarWithOrigin(
            tempDir.resolve("analysis-stub.jar"),
            "dep/Lib",
            "analysis".toByteArray(),
            StubOrigin.ANALYSIS,
        )
        val cache = tempDir.resolve("cache")
        val result = StubClasspathBuilder.prepare(listOf(plainJar("dep/Lib")), listOf(model, analysis), cache)
        assertEquals("analysis", classBytes(result.classpath.single(), "dep/Lib").decodeToString())
        assertEquals(StubOrigin.ANALYSIS, result.stubJarOrigins[analysis])
        assertEquals(StubOrigin.LIBRARY_MODEL, result.stubJarOrigins[model])
        assertTrue(result.stubOriginOverrides.single().contains("analysis"))
        assertTrue(result.stubOriginOverrides.single().contains("library-model"))

        val reversed = StubClasspathBuilder.prepare(
            listOf(plainJar("dep/Lib")),
            listOf(analysis, model),
            cache.resolve("reversed"),
        )
        assertEquals("analysis", classBytes(reversed.classpath.single(), "dep/Lib").decodeToString())
    }

    @Test
    fun `non-SDK classpath owner is not duplicated into sdk stub jar`() {
        val plain = jar(tempDir.resolve("dep.jar"), "dep/Lib", "plain".toByteArray())
        val annotated = jar(tempDir.resolve("dep-stub.jar"), "dep/Lib", "annotated".toByteArray())
        val result = StubClasspathBuilder.prepare(listOf(plain), listOf(annotated), tempDir.resolve("cache"))
        assertEquals(null, result.sdkStubJar)
    }

    @Test
    fun `conflicting duplicate classes fail shadow detector`() {
        val a = jar(tempDir.resolve("a.jar"), "dep/Lib", "a".toByteArray())
        val b = jar(tempDir.resolve("b.jar"), "dep/Lib", "b".toByteArray())
        val error = runCatching {
            StubClasspathBuilder.prepare(emptyList(), listOf(a, b), tempDir.resolve("cache"))
        }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("Shadow conflict"))
    }

    @Test
    fun `annotated classes absent from classpath become sdk stub jar`() {
        val annotated = jar(tempDir.resolve("jdk-stub.jar"), "java/net/URI", "annotated".toByteArray())
        val result = StubClasspathBuilder.prepare(emptyList(), listOf(annotated), tempDir.resolve("cache"))
        assertNotNull(result.sdkStubJar)
        assertEquals(1, result.annotatedClasses)
        assertEquals("annotated", classBytes(result.sdkStubJar!!, "java/net/URI").decodeToString())
    }


    @Test
    fun `duplicate classes across classpath entries keep first occurrence and record warning`() {
        val a = jar(tempDir.resolve("one.jar"), "dep/Lib", "one".toByteArray())
        val b = jar(tempDir.resolve("two.jar"), "dep/Lib", "two".toByteArray())
        val result = StubClasspathBuilder.prepare(listOf(a, b), emptyList(), tempDir.resolve("cache"))
        assertEquals("one", classBytes(result.classpath[0], "dep/Lib").decodeToString())
        assertTrue(ZipFile(result.classpath[1].toFile()).use { it.getEntry("dep/Lib.class") } == null)
        assertTrue(result.shadowWarnings.single().contains("duplicate class dep/Lib"))
    }

    @Test
    fun `input manifest records source roots classpath and stub owners`() {
        val plain = jar(tempDir.resolve("dep.jar"), "dep/Lib", "plain".toByteArray())
        val annotated = jar(tempDir.resolve("dep-stub.jar"), "dep/Lib", "annotated".toByteArray())
        val result = StubClasspathBuilder.prepare(listOf(plain), listOf(annotated), tempDir.resolve("cache"))
        val manifest = tempDir.resolve("manifest/kaa-input-manifest.json")
        StubClasspathBuilder.writeInputManifest(manifest, listOf(tempDir.resolve("src")), listOf(plain), result, listOf(annotated))
        val text = Files.readString(manifest)
        assertTrue(text.contains("sourceRoots"))
        assertTrue(text.contains("dep/Lib"))
        assertTrue(text.contains("stubbedClasspath"))
    }

    private fun jar(path: Path, owner: String, bytes: ByteArray, origin: StubOrigin? = null): Path {
        ZipOutputStream(Files.newOutputStream(path)).use { out ->
            if (origin != null) {
                val marker = ZipEntry(StubOrigin.MARKER_ENTRY)
                marker.time = 0L
                out.putNextEntry(marker)
                out.write((origin.marker + "\n").toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
            val entry = ZipEntry("$owner.class")
            entry.time = 0L
            out.putNextEntry(entry)
            out.write(bytes)
            out.closeEntry()
        }
        return path
    }

    private fun jarWithOrigin(
        path: Path,
        owner: String,
        bytes: ByteArray,
        origin: StubOrigin,
    ): Path = jar(path, owner, bytes, origin)

    private fun plainJar(owner: String): Path {
        val path = tempDir.resolve("plain-${System.nanoTime()}.jar")
        ZipOutputStream(Files.newOutputStream(path)).use { out ->
            val entry = ZipEntry("$owner.class")
            entry.time = 0L
            out.putNextEntry(entry)
            out.write("plain".toByteArray())
            out.closeEntry()
        }
        return path
    }

    private fun classBytes(jar: Path, owner: String): ByteArray = ZipFile(jar.toFile()).use { zip ->
        zip.getInputStream(zip.getEntry("$owner.class")).use { it.readAllBytes() }
    }
}
