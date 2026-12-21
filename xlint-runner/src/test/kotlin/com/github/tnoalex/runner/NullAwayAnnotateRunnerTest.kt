package com.github.tnoalex.runner

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class NullAwayAnnotateRunnerTest {
    @Test
    fun `builds annotator command with config paths and optional suppression`(@TempDir tempDir: Path) {
        val command = NullAwayAnnotateRunner.annotatorCommandLine(
            javaExecutable = "/jdk/bin/java",
            annotatorJar = File(tempDir.toFile(), "annotator.jar"),
            copiedProjectDir = File(tempDir.toFile(), "copy"),
            buildCommand = "mvn -q -DskipTests compile",
            annotatorOutDir = File(tempDir.toFile(), "out"),
            pathsFile = File(tempDir.toFile(), "paths.tsv"),
            nullableAnnotation = "javax.annotation.Nullable",
            initializer = "com.uber.nullaway.annotations.Initializer",
            suppressRemainingAnnotation = "org.jspecify.annotations.NullUnmarked",
            languageLevel = "17",
        )

        assertTrue(command.contains("-bc"))
        assertTrue(command.contains("mvn -q -DskipTests compile").not())
        assertTrue(command.any { it.contains("cd '") && it.contains("mvn -q -DskipTests compile") })
        assertTrue(command.contains("-cn"))
        assertTrue(command.contains("NULLAWAY"))
        assertTrue(command.contains("-sre"))
        assertEquals("17", command.last())
    }
}
