package io.github.xyzboom.xlint.gradle

import org.gradle.api.tasks.SourceSetContainer
import org.gradle.testfixtures.ProjectBuilder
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

    @Test
    fun `hasJavaSources honors custom source set and java srcDirs`() {
        val projectDir = File(tempDir, "custom-source-set").apply { mkdirs() }
        val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        project.pluginManager.apply("java")
        project.extensions.getByType(SourceSetContainer::class.java)
            .getByName("main")
            .java
            .srcDir("custom/java")
        val javaFile = File(projectDir, "custom/java/demo/Sample.java")
        javaFile.parentFile.mkdirs()
        javaFile.writeText("package demo; class Sample {}")

        assertTrue(AndroidSourceSetSupport.hasJavaSources(project, "main"))
    }

    class FakeAndroid(
        private val compileSdk: Int? = null,
        private val preview: String? = null,
    ) {
        fun getCompileSdk(): Int? = compileSdk
        fun getCompileSdkPreview(): String? = preview
    }
}
