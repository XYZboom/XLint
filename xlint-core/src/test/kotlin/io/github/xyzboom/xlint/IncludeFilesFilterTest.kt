package io.github.xyzboom.xlint

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class IncludeFilesFilterTest {
    @Test
    fun resolvesRelativeIncludeFilesAgainstSourceRoot(@TempDir root: Path) {
        val file = root.resolve("src/main/A.kt")
        Files.createDirectories(file.parent)
        Files.writeString(file, "")
        assertEquals(
            setOf(file.toAbsolutePath().normalize()),
            resolveIncludedFilePaths(listOf("src/main/A.kt"), root),
        )
    }

    @Test
    fun keepsAbsoluteIncludeFiles(@TempDir tempDir: Path) {
        val root = tempDir.resolve("project")
        Files.createDirectories(root)
        val file = tempDir.resolve("elsewhere/B.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, "")
        assertEquals(
            setOf(file.toAbsolutePath().normalize()),
            resolveIncludedFilePaths(listOf(file.toString()), root),
        )
    }

    @Test
    fun rejectsMissingIncludeFiles(@TempDir root: Path) {
        val error = assertThrows(IllegalArgumentException::class.java) {
            resolveIncludedFilePaths(listOf("missing.kt"), root)
        }
        assertTrue(error.message!!.contains("missing.kt"))
        assertTrue(error.message!!.contains("does not exist"))
    }

    @Test
    fun emptyIncludeFilesDisablesFiltering() {
        assertTrue(resolveIncludedFilePaths(emptyList(), Path.of("/tmp/xlint-project")).isEmpty())
    }
}
