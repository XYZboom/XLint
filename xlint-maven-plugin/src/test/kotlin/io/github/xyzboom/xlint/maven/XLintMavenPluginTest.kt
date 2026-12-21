package io.github.xyzboom.xlint.maven

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import javax.xml.parsers.DocumentBuilderFactory
import org.apache.maven.model.Build
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.project.MavenProject

class XLintMavenPluginTest {
    @Test
    fun `plugin descriptor exposes check and library models goals`() {
        val stream = javaClass.classLoader.getResourceAsStream("META-INF/maven/plugin.xml")
        assertNotNull(stream)
        val doc = stream!!.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
        assertEquals("xlint", doc.getElementsByTagName("goalPrefix").item(0).textContent)
        val goals = doc.getElementsByTagName("goal")
        val names = (0 until goals.length).map { goals.item(it).textContent }.toSet()
        assertEquals(setOf("check", "library-models", "annotate", "stub"), names)
    }

    @Test
    fun `executable runner jar uses the jar directly`(@TempDir tempDir: Path) {
        val runnerJar = File(tempDir.toFile(), "xlint-runner.jar")
        writeJar(runnerJar, "com.github.tnoalex.runner.XLintRunner")
        val configFile = File(tempDir.toFile(), "xlint-run.json")
        val runner = XLintMavenRunner(null, runnerJar, File(System.getProperty("java.home")), null)

        val command = runner.buildConfigCommand(configFile)

        assertTrue(command.contains("-jar"))
        assertTrue(command.contains(runnerJar.absolutePath))
        assertEquals(configFile.absolutePath, command.last())
    }

    @Test
    fun `tool commands use the runner classpath and requested main class`(@TempDir tempDir: Path) {
        val runnerJar = File(tempDir.toFile(), "xlint-runner.jar")
        writeJar(runnerJar, "com.github.tnoalex.runner.XLintRunner")
        val runner = XLintMavenRunner(null, runnerJar, File(System.getProperty("java.home")), null)

        val command = runner.buildToolCommand("converter.Main", listOf("out.jar"))

        assertEquals("converter.Main", command[command.indexOf("converter.Main")])
        assertEquals("out.jar", command.last())
        assertTrue(command.contains(runnerJar.absolutePath))
    }

    @Test
    fun `source analysis detects mixed languages and puts source roots first`(@TempDir tempDir: Path) {
        val empty = Files.createDirectories(tempDir.resolve("generated")).toFile()
        val javaRoot = Files.createDirectories(tempDir.resolve("src/main/java")).toFile()
        val kotlinRoot = Files.createDirectories(tempDir.resolve("src/main/kotlin")).toFile()
        Files.writeString(javaRoot.toPath().resolve("A.java"), "class A {}")
        Files.writeString(kotlinRoot.toPath().resolve("B.kt"), "class B")

        val result = XLintMavenInputs.analyze(listOf(empty, javaRoot, kotlinRoot))

        assertEquals("kotlin", result.majorLanguage)
        assertEquals("java", result.withLanguage)
        assertEquals(empty, result.roots.last())
    }

    @Test
    fun `source roots derive sibling Kotlin directory from Maven source directory`(@TempDir tempDir: Path) {
        val javaRoot = Files.createDirectories(tempDir.resolve("custom-src/java")).toFile()
        val kotlinRoot = Files.createDirectories(tempDir.resolve("custom-src/kotlin")).toFile()
        val project = MavenProject()
        val build = Build()
        build.directory = tempDir.resolve("custom-target").toString()
        build.sourceDirectory = javaRoot.absolutePath
        project.build = build
        project.addCompileSourceRoot(javaRoot.absolutePath)

        val roots = XLintMavenInputs.collectSourceRoots(project, null, tempDir.toFile())

        assertEquals(
            setOf(javaRoot.canonicalFile, kotlinRoot.canonicalFile),
            roots.toSet(),
        )
    }

    @Test
    fun `explicit include files are validated`(@TempDir tempDir: Path) {
        val existing = Files.writeString(tempDir.resolve("A.kt"), "class A").toFile()
        assertEquals(
            listOf(existing.canonicalPath),
            XLintMavenInputs.resolveIncludeFiles(tempDir.toFile(), listOf("A.kt")),
        )
        assertThrows(MojoExecutionException::class.java) {
            XLintMavenInputs.resolveIncludeFiles(tempDir.toFile(), listOf("missing.kt"))
        }
    }

    @Test
    fun `invalid stub jars fail before launching the runner`(@TempDir tempDir: Path) {
        assertThrows(MojoExecutionException::class.java) {
            XLintMavenInputs.resolveExistingFiles(
                tempDir.toFile(),
                listOf(File(tempDir.toFile(), "missing.jar")),
                "XLint stub JAR",
            )
        }
    }


    @Test
    fun `jvm target prefers user properties over project properties`() {
        val projectProps = Properties().apply { setProperty("maven.compiler.release", "17") }
        val userProps = Properties().apply { setProperty("maven.compiler.release", "21") }
        assertEquals(
            "21",
            XLintMavenInputs.defaultJvmTarget(
                configured = null,
                projectProperties = projectProps,
                userProperties = userProps,
                systemProperties = null,
            ),
        )
        assertEquals(
            "18",
            XLintMavenInputs.defaultJvmTarget("18", projectProps, userProps, null),
        )
    }


    @Test
    fun `discovers local generated stub jars`(@TempDir tempDir: Path) {
        val annotatorDir = Files.createDirectories(tempDir.resolve("nullaway-annotator")).toFile()
        val stub = Files.write(File(annotatorDir, "stub.jar").toPath(), byteArrayOf(0x50, 0x4b)).toFile()
        val project = MavenProject().apply {
            build = Build().apply { directory = tempDir.toFile().absolutePath }
        }
        assertEquals(
            listOf(stub.canonicalPath),
            XLintMavenInputs.collectDefaultStubJars(project, null, false).map { it.canonicalPath },
        )
    }

    private fun writeJar(file: File, mainClass: String? = null) {
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            if (mainClass != null) mainAttributes[Attributes.Name.MAIN_CLASS] = mainClass
        }
        JarOutputStream(file.outputStream(), manifest).use { }
    }
}
