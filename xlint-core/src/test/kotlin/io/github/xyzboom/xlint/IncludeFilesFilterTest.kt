package io.github.xyzboom.xlint

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class IncludeFilesFilterTest {
    @Test
    fun resolvesRelativeIncludeFilesAgainstSourceRoot() {
        val root = Path.of("/tmp/xlint-project")
        assertEquals(
            setOf(Path.of("/tmp/xlint-project/src/main/A.kt").normalize()),
            resolveIncludedFilePaths(listOf("src/main/A.kt"), root),
        )
    }

    @Test
    fun keepsAbsoluteIncludeFiles() {
        val root = Path.of("/tmp/xlint-project")
        assertEquals(
            setOf(Path.of("/tmp/elsewhere/B.java").normalize()),
            resolveIncludedFilePaths(listOf("/tmp/elsewhere/B.java"), root),
        )
    }

    @Test
    fun emptyIncludeFilesDisablesFiltering() {
        assertTrue(resolveIncludedFilePaths(emptyList(), Path.of("/tmp/xlint-project")).isEmpty())
    }
}
