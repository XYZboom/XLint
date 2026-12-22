package io.github.xyzboom.xlint.gradle

import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class NullAwayGradleSupportStubTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `kotlin only consumer receives transitive java project stub jars`() {
        val rootDir = File(tempDir, "root").apply { mkdirs() }
        val root = ProjectBuilder.builder()
            .withName("root")
            .withProjectDir(rootDir)
            .build()

        fun child(name: String): Project {
            val dir = File(rootDir, name).apply { mkdirs() }
            return ProjectBuilder.builder()
                .withName(name)
                .withParent(root)
                .withProjectDir(dir)
                .build()
        }

        val plugin = XLintGradlePlugin()
        val base = child("base").also { project ->
            project.pluginManager.apply("java")
            plugin.apply(project)
            File(project.projectDir, "src/main/java/base").apply { mkdirs() }
        }
        val bridge = child("bridge").also { project ->
            project.pluginManager.apply("java")
            plugin.apply(project)
        }
        val app = child("app").also { project ->
            project.pluginManager.apply("java")
        }

        File(base.projectDir, "src/main/java/base/Base.java").writeText(
            """
            package base;
            public class Base {
                public String value() { return null; }
            }
            """.trimIndent()
        )

        bridge.dependencies.add("implementation", bridge.project(":base"))
        app.dependencies.add("implementation", app.project(":bridge"))

        val baseStub = base.extensions.getByType(XLintExtension::class.java)
            .nullAwayAnnotator.stubFile.get().asFile
        baseStub.parentFile.mkdirs()
        baseStub.writeText("stub")

        val appExtension = app.extensions.create("xlint", XLintExtension::class.java)
        val toolClasspath = app.configurations.create("xlintToolClasspath")
        val support = NullAwayGradleSupport(app, appExtension, toolClasspath)
        support.configure()

        val jars = support.stubJars().map { it.canonicalFile }
        assertTrue(
            baseStub.canonicalFile in jars,
            "transitive Java stub should be visible to Kotlin-only module; got $jars",
        )
    }

    @Test
    fun `sibling module does not receive unrelated transitive project stubs`() {
        val rootDir = File(tempDir, "sibling-root").apply { mkdirs() }
        val root = ProjectBuilder.builder()
            .withName("root")
            .withProjectDir(rootDir)
            .build()

        fun child(name: String): Project {
            val dir = File(rootDir, name).apply { mkdirs() }
            return ProjectBuilder.builder()
                .withName(name)
                .withParent(root)
                .withProjectDir(dir)
                .build()
        }

        val plugin = XLintGradlePlugin()
        val base = child("base").also { project ->
            project.pluginManager.apply("java")
            plugin.apply(project)
            File(project.projectDir, "src/main/java/base").apply { mkdirs() }
        }
        val bridge = child("bridge").also { project ->
            project.pluginManager.apply("java")
            plugin.apply(project)
        }
        val app = child("app").also { project ->
            project.pluginManager.apply("java")
        }
        val isolated = child("isolated").also { project ->
            project.pluginManager.apply("java")
        }

        File(base.projectDir, "src/main/java/base/Base.java").writeText(
            """
            package base;
            public class Base {
                public String value() { return null; }
            }
            """.trimIndent()
        )

        bridge.dependencies.add("implementation", bridge.project(":base"))
        app.dependencies.add("implementation", app.project(":bridge"))

        val baseStub = base.extensions.getByType(XLintExtension::class.java)
            .nullAwayAnnotator.stubFile.get().asFile
        baseStub.parentFile.mkdirs()
        baseStub.writeText("stub")

        fun supportFor(target: Project): NullAwayGradleSupport {
            val targetExtension = target.extensions.create("xlint", XLintExtension::class.java)
            val toolClasspath = target.configurations.create("xlintToolClasspath")
            return NullAwayGradleSupport(target, targetExtension, toolClasspath).apply { configure() }
        }

        assertTrue(
            baseStub.canonicalFile in supportFor(app).stubJars().map { it.canonicalFile },
            "app should see base stub through bridge",
        )
        assertTrue(
            baseStub.canonicalFile !in supportFor(isolated).stubJars().map { it.canonicalFile },
            "unrelated sibling must not inherit base stub",
        )
    }
}
