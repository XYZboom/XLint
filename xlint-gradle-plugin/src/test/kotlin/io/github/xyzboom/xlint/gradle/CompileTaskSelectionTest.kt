package io.github.xyzboom.xlint.gradle

import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class CompileTaskSelectionTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `selects Android variant JavaCompile from AGP variant model and reports unknown variant`() {
        val projectDir = File(tempDir, "project").apply { mkdirs() }
        val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        project.pluginManager.apply("java")
        val compileJava = project.tasks.named("compileJava", JavaCompile::class.java).get()
        val debug = FakeAndroidVariant("debug", true, compileJava)
        val release = FakeAndroidVariant("release", false, compileJava)
        project.extensions.add(
            "androidComponents",
            FakeAndroidComponents(listOf(debug, release)),
        )

        AndroidVariantCompileTasks.register(project)

        assertEquals(listOf(compileJava), selectJavaCompileTasks(project, "main", null))
        assertEquals(listOf(compileJava), selectJavaCompileTasks(project, "main", "release"))
        val error = assertThrows(GradleException::class.java) {
            selectJavaCompileTasks(project, "main", "staging")
        }
        assertEquals(
            "Unknown XLint Android variant 'staging' for :. Available variants: debug, release",
            error.message,
        )
    }


    @Test
    fun `resolves Android variant task name when AGP has no configureJavaCompileTask callback`() {
        val projectDir = File(tempDir, "project").apply { mkdirs() }
        val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        project.pluginManager.apply("java")
        val compileJava = project.tasks.named("compileJava", JavaCompile::class.java).get()
        project.extensions.add(
            "androidComponents",
            FakeAndroidComponents(listOf(FakeNameOnlyAndroidVariant("main", true, "compileJava"))),
        )

        AndroidVariantCompileTasks.register(project)

        assertEquals(listOf(compileJava), selectJavaCompileTasks(project, "main", null))
    }

    private class FakeAndroidComponents(
        private val variants: List<Any>,
    ) {
        fun selector(): Any = Any()

        fun onVariants(selector: Any, action: Action<Any>) {
            variants.forEach { action.execute(it) }
        }
    }

    private class FakeAndroidVariant(
        private val variantName: String,
        private val variantDebuggable: Boolean,
        private val compileTask: JavaCompile,
    ) {
        fun getName(): String = variantName

        fun getDebuggable(): Boolean = variantDebuggable

        fun configureJavaCompileTask(action: Action<Any>) {
            action.execute(compileTask)
        }
    }
}

    private class FakeNameOnlyAndroidVariant(
        private val variantName: String,
        private val variantDebuggable: Boolean,
        private val compileTaskName: String,
    ) {
        fun getName(): String = variantName

        fun getDebuggable(): Boolean = variantDebuggable

        fun computeTaskName(prefix: String, suffix: String): String =
            if (prefix == "compile" && suffix == "JavaWithJavac") compileTaskName else "$prefix${variantName}${suffix}"
    }
