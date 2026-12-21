package io.github.xyzboom.xlint.gradle

import org.gradle.testfixtures.ProjectBuilder
import org.gradle.api.tasks.compile.JavaCompile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AndroidSourceSetSupportTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `resolveAndroidJar falls back to local properties and compile sdk`() {
        val sdkDir = File(tempDir, "sdk").apply { mkdirs() }
        val androidJar = File(sdkDir, "platforms/android-36/android.jar").apply {
            parentFile.mkdirs()
            writeText("stub")
        }
        val projectDir = File(tempDir, "project").apply { mkdirs() }
        File(projectDir, "local.properties").writeText("sdk.dir=${sdkDir.absolutePath}\n")
        val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        project.extensions.add("android", FakeAndroid(compileSdk = 36))

        val resolved = AndroidSourceSetSupport.resolveAndroidJar(project)

        assertEquals(androidJar.canonicalFile, resolved?.canonicalFile)
    }

    @Test
    fun `collectJavaCompileClasspath reads generated jars and compile output from build task`() {
        val projectDir = File(tempDir, "project").apply { mkdirs() }
        val generatedJar = File(projectDir, "custom-build-out/R.jar").apply {
            parentFile.mkdirs()
            writeText("jar")
        }
        val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        project.pluginManager.apply("java")
        val compileTask = project.tasks.named("compileJava", JavaCompile::class.java)
        val outputDir = compileTask.get().destinationDirectory.get().asFile.apply {
            mkdirs()
            File(this, "generated/BuildConfig.class").apply {
                parentFile.mkdirs()
                writeText("class")
            }
        }
        compileTask.configure {
            it.classpath += project.files(generatedJar)
        }

        val classpath = AndroidSourceSetSupport.collectJavaCompileClasspath(project, "main")

        assertTrue(generatedJar.canonicalFile in classpath.map { it.canonicalFile })
        assertTrue(
            outputDir.canonicalFile in classpath.map { it.canonicalFile },
            "JavaCompile destinationDirectory should be included; got $classpath",
        )
    }

    @Test
    fun `selectJavaCompileTasks follows configured source set task name`() {
        val projectDir = File(tempDir, "project").apply { mkdirs() }
        val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        project.pluginManager.apply("java")
        val integration = project.extensions
            .getByType(org.gradle.api.tasks.SourceSetContainer::class.java)
            .create("integration")
        integration.java.srcDir(File(projectDir, "generated-integration").apply {
            mkdirs()
            File(this, "Generated.java").writeText("class Generated {}")
        })
        val expected = project.tasks.named("compileIntegrationJava", JavaCompile::class.java).get()

        val selected = selectJavaCompileTasks(project, "integration", null)

        assertEquals(listOf(expected), selected)
    }

    @Test
    fun `resolveAndroidJar supports preview codename`() {
        val sdkDir = File(tempDir, "sdk").apply { mkdirs() }
        val platformDir = File(sdkDir, "platforms/android-Baklava").apply { mkdirs() }
        File(platformDir, "source.properties").writeText("AndroidVersion.CodeName=Baklava\n")
        val androidJar = File(platformDir, "android.jar").apply { writeText("stub") }
        val projectDir = File(tempDir, "project").apply { mkdirs() }
        File(projectDir, "local.properties").writeText("sdk.dir=${sdkDir.absolutePath}\n")
        val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        project.extensions.add("android", FakeAndroid(preview = "Baklava"))

        val resolved = AndroidSourceSetSupport.resolveAndroidJar(project)

        assertEquals(androidJar.canonicalFile, resolved?.canonicalFile)
    }

    class FakeAndroid(
        private val compileSdk: Int? = null,
        private val preview: String? = null,
    ) {
        fun getCompileSdk(): Int? = compileSdk
        fun getCompileSdkPreview(): String? = preview
    }
}
