package io.github.xyzboom.xlint.gradle

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class NullAwayAnnotatorRunnerTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `prepares disposable gradle home with skeleton classpath injection`() {
        val workRoot = File(tempDir, "work").apply { mkdirs() }
        val skeletonJar = File(tempDir, "skeleton.jar").apply { writeText("skeleton") }

        val home = NullAwayAnnotatorRunner.prepareGradleUserHomeWithSkeleton(workRoot, skeletonJar)

        assertNotNull(home, "disposable GRADLE_USER_HOME should be created")
        val initScript = File(home!!, "init.d/00-xlint-kotlin-skeleton.gradle")
        assertTrue(initScript.isFile, "skeleton injection init script should exist")
        val text = initScript.readText()
        assertTrue(skeletonJar.absolutePath in text, "init script must reference the skeleton jar")
        assertTrue(text.contains("JavaCompile"), "init script must target JavaCompile tasks")
        assertTrue(text.contains("projectsEvaluated"), "init script must run after projects are evaluated")
    }
}
