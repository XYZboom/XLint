package com.github.tnoalex.runner

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class XLintRunConfigIOTest {
    @Test
    fun `round trips the shared runner config`(@TempDir tempDir: Path) {
        val config = XLintRunConfig(
            sourcePaths = listOf("/tmp/src"),
            sourcePath = "/tmp/src",
            classpath = listOf("/tmp/classes"),
            includeFiles = listOf("A.kt"),
            resultOutPath = "/tmp/out",
            resultOutPrefix = "sample",
            resultFormats = listOf("JSON"),
            overlayCacheDir = "/tmp/cache",
            stubJars = listOf("/tmp/library-models-stub.jar"),
        )

        val file = tempDir.resolve("nested/run.json")
        XLintRunConfigIO.write(config, file)
        val text = file.toFile().readText()
        assertTrue(text.contains("\"stubJars\""))
        assertEquals(config, XLintRunConfigIO.read(file))
    }
}
