package io.github.xyzboom.xlint.gradle

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class NullAwayStubPlannerTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `maps class dirs into work copy and requires class records`() {
        val root = File(tempDir, "root").apply { mkdirs() }
        val work = File(tempDir, "work").apply { mkdirs() }
        val classes = File(root, "app/build/classes/java/main").apply { mkdirs() }
        val copiedClasses = File(work, "app/build/classes/java/main").apply { mkdirs() }
        val recordsDir = File(work, "app/build/nullaway-annotator/annotator/0").apply { mkdirs() }
        val records = File(recordsDir, "class_records.tsv").apply { writeText("header\n") }

        val plan = NullAwayStubPlanner.plan(
            classesDirs = listOf(classes),
            rootProjectDir = root,
            workRoot = work,
            relativeProjectPath = "app",
            annotatorOutputPath = "build/nullaway-annotator/annotator",
        )

        assertEquals(listOf(copiedClasses.canonicalFile), plan.classDirs.map { it.canonicalFile })
        assertEquals(records.canonicalFile, plan.classRecords.canonicalFile)
    }

    @Test
    fun `fails when class records missing`() {
        val root = File(tempDir, "root").apply { mkdirs() }
        val work = File(tempDir, "work").apply { mkdirs() }
        val classes = File(root, "app/build/classes/java/main").apply { mkdirs() }
        File(work, "app/build/classes/java/main").mkdirs()
        val error = runCatching {
            NullAwayStubPlanner.plan(
                listOf(classes),
                root,
                work,
                "app",
                "build/nullaway-annotator/annotator",
            )
        }.exceptionOrNull()
        assertTrue(error is GradleException)
        assertTrue(error?.message?.contains("class_records.tsv") == true)
    }
}
