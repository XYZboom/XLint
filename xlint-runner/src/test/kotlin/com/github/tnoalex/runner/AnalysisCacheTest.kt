package com.github.tnoalex.runner

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class AnalysisCacheTest {
    @TempDir
    lateinit var tempDir: Path

    private fun config(resultOut: Path) = XLintRunConfig(
        sourcePath = "unused",
        resultOutPath = resultOut.toString(),
        resultFormats = listOf("JSON"),
    )

    private fun result() = StubClasspathBuilder.Result(
        classpath = emptyList(),
        stubbedEntries = 0,
        annotatedClasses = 0,
        cacheHits = 0,
        sdkStubJar = null,
        stubOwners = setOf("dep/Lib"),
    )

    @Test
    fun `key is path independent and changes when one Kotlin source changes`() {
        val first = Files.createDirectories(tempDir.resolve("a/src"))
        val second = Files.createDirectories(tempDir.resolve("b/src"))
        Files.writeString(first.resolve("Main.kt"), "fun main() = 1\n")
        Files.writeString(second.resolve("Main.kt"), "fun main() = 1\n")
        val key1 = AnalysisCache.key(config(tempDir.resolve("out")), listOf(first), emptyList(), emptyList(), result())
        val key2 = AnalysisCache.key(config(tempDir.resolve("out")), listOf(second), emptyList(), emptyList(), result())
        assertEquals(key1, key2)

        Files.writeString(second.resolve("Main.kt"), "fun main() = 2\n")
        val changed = AnalysisCache.key(config(tempDir.resolve("out")), listOf(second), emptyList(), emptyList(), result())
        assertNotEquals(key1, changed)
    }

    @Test
    fun `key changes when the XLint build fingerprint changes`() {
        val source = Files.createDirectories(tempDir.resolve("src"))
        Files.writeString(source.resolve("Main.kt"), "fun main() = 1\n")
        val base = config(tempDir.resolve("out"))
        val first = AnalysisCache.key(
            base, listOf(source), emptyList(), emptyList(), result(),
            xlintBuildFingerprint = "1.0-SNAPSHOT|build-a",
        )
        val second = AnalysisCache.key(
            base, listOf(source), emptyList(), emptyList(), result(),
            xlintBuildFingerprint = "1.0-SNAPSHOT|build-b",
        )
        assertNotEquals(first, second)
    }

    @Test
    fun `cold and warm runs restore identical result files`() {
        val source = Files.createDirectories(tempDir.resolve("src"))
        Files.writeString(source.resolve("Main.kt"), "fun main() = 1\n")
        val out = Files.createDirectories(tempDir.resolve("out"))
        Files.writeString(out.resolve("report.json"), "{\"issues\":[]}")
        val cacheRoot = tempDir.resolve("cache")
        val key = AnalysisCache.key(config(out), listOf(source), emptyList(), emptyList(), result())
        AnalysisCache.store(cacheRoot, key, out, "console")
        val entry = AnalysisCache.lookup(cacheRoot, key)
        assertTrue(entry != null)
        val restored = Files.createDirectories(tempDir.resolve("restored"))
        AnalysisCache.restore(entry!!, restored)
        assertEquals("{\"issues\":[]}", Files.readString(restored.resolve("report.json")))
        assertEquals("console", AnalysisCache.readConsole(entry))
    }
}
