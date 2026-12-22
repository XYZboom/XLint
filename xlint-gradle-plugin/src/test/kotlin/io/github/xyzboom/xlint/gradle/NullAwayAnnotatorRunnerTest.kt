package io.github.xyzboom.xlint.gradle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class NullAwayAnnotatorRunnerTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `omits suppress remaining errors flag by default`() {
        val commandLine = commandLine(suppressRemainingAnnotation = null)
        assertTrue("-sre" !in commandLine, "default pipeline must not pass -sre")
    }

    @Test
    fun `passes suppress remaining errors annotation only when requested`() {
        val commandLine = commandLine(
            suppressRemainingAnnotation = "org.jspecify.annotations.NullUnmarked"
        )
        val index = commandLine.indexOf("-sre")
        assertTrue(index >= 0, "-sre should be present when explicitly enabled")
        assertTrue(
            commandLine.getOrNull(index + 1) == "org.jspecify.annotations.NullUnmarked",
            "-sre must be followed by the configured annotation",
        )
    }

    private fun commandLine(suppressRemainingAnnotation: String?): List<String> {
        val out = File(tempDir, "out").apply { mkdirs() }
        return NullAwayAnnotatorRunner.annotatorCommandLine(
            javaExecutable = "java",
            annotatorJar = File(tempDir, "annotator.jar"),
            copiedProjectDir = File(tempDir, "project"),
            buildCommand = "./gradlew compileJava",
            annotatorOutDir = out,
            pathsFile = File(out, "paths.tsv"),
            nullableAnnotation = "javax.annotation.Nullable",
            initializer = "com.uber.nullaway.annotations.Initializer",
            suppressRemainingAnnotation = suppressRemainingAnnotation,
            languageLevel = "17",
        )
    }

    @Test
    fun `copies build-provided source files while skipping other build outputs`() {
        val source = File(tempDir, "source").apply { mkdirs() }
        File(source, "src/main/java/app/Main.java").apply {
            parentFile.mkdirs()
            writeText("package app; class Main {}")
        }
        val buildConfig = File(source, "build/generated/source/buildConfig/debug/app/BuildConfig.java").apply {
            parentFile.mkdirs()
            writeText("package app; public final class BuildConfig {}")
        }
        val generatedKotlin = File(source, "custom-generated/app/Generated.kt").apply {
            parentFile.mkdirs()
            writeText("package app\nclass Generated")
        }
        val generatedJar = File(source, "build/generated/R.jar").apply {
            parentFile.mkdirs()
            writeBytes(byteArrayOf(0x50, 0x4b, 0x05, 0x06, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        }
        File(source, "build/intermediates/classes/app/Main.class").apply {
            parentFile.mkdirs()
            writeText("class")
        }
        File(source, "build/reports/xlint/result.json").apply {
            parentFile.mkdirs()
            writeText("{}")
        }
        val target = File(tempDir, "target").apply { mkdirs() }

        NullAwayAnnotatorRunner.copyDirectory(
            source,
            target,
            extraSourceFiles = listOf(buildConfig, generatedKotlin, generatedJar),
        )

        assertTrue(File(target, "src/main/java/app/Main.java").isFile)
        assertTrue(File(target, "build/generated/source/buildConfig/debug/app/BuildConfig.java").isFile)
        assertTrue(File(target, "build/generated/R.jar").isFile)
        assertTrue(File(target, "custom-generated/app/Generated.kt").isFile)
        assertTrue(!File(target, "build/intermediates/classes/app/Main.class").exists())
        assertTrue(!File(target, "build/reports/xlint/result.json").exists())
    }

    @Test
    fun `collects Java compile sources configured by the build tool`() {
        val projectDir = File(tempDir, "project").apply { mkdirs() }
        val generatedDir = File(projectDir, "custom-generated-src").apply { mkdirs() }
        File(generatedDir, "generated/Generated.java").apply {
            parentFile.mkdirs()
            writeText("package generated; class Generated {}")
        }
        val project = org.gradle.testfixtures.ProjectBuilder.builder()
            .withProjectDir(projectDir)
            .build()
        project.pluginManager.apply("java")
        project.extensions.getByType(org.gradle.api.tasks.SourceSetContainer::class.java)
            .getByName("main")
            .java
            .srcDir(generatedDir)

        val files = collectMainJavaCompileSourceFiles(project)

        assertTrue(
            files.any { it.canonicalFile == File(generatedDir, "generated/Generated.java").canonicalFile },
            "JavaCompile task source should expose build-tool provided generated sources; got $files",
        )
    }

    @Test
    fun `collects project-local generated jars from JavaCompile classpath`() {
        val projectDir = File(tempDir, "jar-project").apply { mkdirs() }
        val generatedJar = File(projectDir, "build/generated/R.jar").apply {
            parentFile.mkdirs()
            writeBytes(byteArrayOf(0x50, 0x4b, 0x05, 0x06, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        }
        val externalJar = File(tempDir, "external.jar").apply { writeBytes(generatedJar.readBytes()) }
        val project = org.gradle.testfixtures.ProjectBuilder.builder()
            .withProjectDir(projectDir)
            .build()
        project.pluginManager.apply("java")
        val compileJava = project.tasks.getByName("compileJava") as org.gradle.api.tasks.compile.JavaCompile
        compileJava.classpath = project.files(generatedJar, externalJar)

        val files = collectMainJavaCompileGeneratedJarFiles(project)

        assertEquals(listOf(generatedJar.canonicalPath), files.map { it.canonicalPath })
    }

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
