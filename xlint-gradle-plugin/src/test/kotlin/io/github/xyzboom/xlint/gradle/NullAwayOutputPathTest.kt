package io.github.xyzboom.xlint.gradle

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class NullAwayOutputPathTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `relative annotator output path is derived from the configured output directory`() {
        val root = File(tempDir, "root").apply { mkdirs() }
        val projectDir = File(root, "app").apply { mkdirs() }
        val outputDir = File(projectDir, "custom-build/annotator").apply { mkdirs() }

        assertEquals(
            "custom-build/annotator",
            relativeAnnotatorOutputPath(projectDir, root, outputDir),
        )

        val rootBuildOutput = File(root, "shared-build/annotator").apply { mkdirs() }
        assertEquals(
            "../shared-build/annotator",
            relativeAnnotatorOutputPath(projectDir, root, rootBuildOutput),
        )
    }

    @Test
    fun `relative annotator output path rejects directories outside the root project`() {
        val root = File(tempDir, "root").apply { mkdirs() }
        val projectDir = File(root, "app").apply { mkdirs() }
        val outside = File(tempDir, "outside/annotator").apply { mkdirs() }

        val error = assertThrows(GradleException::class.java) {
            relativeAnnotatorOutputPath(projectDir, root, outside)
        }
        assertEquals(
            true,
            error.message?.contains("must be inside the root project directory") == true,
        )
    }

    @Test
    fun `resolves annotator output inside the disposable work root`() {
        val workRoot = File(tempDir, "work").apply { mkdirs() }
        val copiedProject = File(workRoot, "app").apply { mkdirs() }

        assertEquals(
            File(workRoot, "shared-build/annotator").canonicalFile,
            NullAwayAnnotatorRunner.resolveAnnotatorOutputDir(
                copiedProject,
                workRoot,
                "../shared-build/annotator",
            ).canonicalFile,
        )

        val outside = File(tempDir, "outside/annotator")
        assertThrows(GradleException::class.java) {
            NullAwayAnnotatorRunner.resolveAnnotatorOutputDir(
                copiedProject,
                workRoot,
                outside.absolutePath,
            )
        }
    }
}
