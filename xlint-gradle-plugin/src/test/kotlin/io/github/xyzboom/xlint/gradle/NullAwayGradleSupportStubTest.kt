package io.github.xyzboom.xlint.gradle

import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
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
        assertEquals(
            listOf(baseStub.canonicalFile),
            jars,
            "transitive Java stub should be the exact upstream stub set for a Kotlin-only module",
        )
    }

    @Test
    fun `different consumers do not share source-set keyed dependency results`() {
        val rootDir = File(tempDir, "source-set-cache-root").apply { mkdirs() }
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
        fun javaStubProject(name: String): Pair<Project, File> {
            val project = child(name)
            project.pluginManager.apply("java")
            plugin.apply(project)
            val src = File(project.projectDir, "src/main/java/$name/$name.java")
            src.parentFile.mkdirs()
            src.writeText(
                "package $name; public class $name { public String value() { return null; } }"
            )
            val stub = project.extensions.getByType(XLintExtension::class.java)
                .nullAwayAnnotator.stubFile.get().asFile
            stub.parentFile.mkdirs()
            stub.writeText("stub")
            return project to stub
        }

        val (_, specialStub) = javaStubProject("specialDep")
        val bridge = child("bridge")
        bridge.pluginManager.apply("java")
        bridge.extensions.getByType(org.gradle.api.tasks.SourceSetContainer::class.java)
            .create("special")
        bridge.dependencies.add("specialImplementation", bridge.project(":specialDep"))

        fun consumer(name: String, sourceSet: String): NullAwayGradleSupport {
            val project = child(name)
            project.pluginManager.apply("java")
            project.dependencies.add("implementation", project.project(":bridge"))
            val extension = project.extensions.create("xlint", XLintExtension::class.java)
            extension.sourceSet.set(sourceSet)
            val toolClasspath = project.configurations.create("xlintToolClasspath")
            return NullAwayGradleSupport(project, extension, toolClasspath).apply { configure() }
        }

        val mainJars = consumer("appMain", "main").stubJars().map { it.canonicalFile }
        assertEquals(emptyList<File>(), mainJars, "main consumer must not inherit special-source-set dependency")

        val specialJars = consumer("appSpecial", "special").stubJars().map { it.canonicalFile }
        assertEquals(
            listOf(specialStub.canonicalFile),
            specialJars,
            "special consumer must see the special-source-set upstream stub",
        )
    }

    @Test
    fun `fallback dependency scan ignores test configurations`() {
        val rootDir = File(tempDir, "fallback-root").apply { mkdirs() }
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
        fun javaStubProject(name: String): Pair<Project, File> {
            val project = child(name)
            project.pluginManager.apply("java")
            plugin.apply(project)
            val src = File(project.projectDir, "src/main/java/$name/$name.java")
            src.parentFile.mkdirs()
            src.writeText("package $name; public class $name {}")
            val stub = project.extensions.getByType(XLintExtension::class.java)
                .nullAwayAnnotator.stubFile.get().asFile
            stub.parentFile.mkdirs()
            stub.writeText("stub")
            return project to stub
        }

        val (_, mainStub) = javaStubProject("mainDep")
        val (_, testStub) = javaStubProject("testHelper")
        val bridge = child("noSourceSetBridge")
        bridge.configurations.create("compileClasspath").apply {
            isCanBeResolved = true
            isCanBeConsumed = false
        }
        bridge.dependencies.add("compileClasspath", bridge.project(":mainDep"))
        bridge.configurations.create("testRuntimeClasspath").apply {
            isCanBeResolved = true
            isCanBeConsumed = false
        }
        bridge.dependencies.add("testRuntimeClasspath", bridge.project(":testHelper"))

        val app = child("app")
        app.pluginManager.apply("java")
        app.dependencies.add("implementation", app.project(":noSourceSetBridge"))
        val extension = app.extensions.create("xlint", XLintExtension::class.java)
        val toolClasspath = app.configurations.create("xlintToolClasspath")
        val jars = NullAwayGradleSupport(app, extension, toolClasspath)
            .apply { configure() }
            .stubJars()
            .map { it.canonicalFile }

        assertEquals(
            listOf(mainStub.canonicalFile),
            jars,
            "only main compile/runtime configurations may contribute upstream project stubs; " +
                "test-only stub ${testStub.name} must be excluded",
        )
    }

    @Test
    fun `generated java source root keeps upstream module eligible before generation`() {
        val rootDir = File(tempDir, "generated-root").apply { mkdirs() }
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
        val base = child("generatedBase")
        base.pluginManager.apply("java")
        val generatedDir = File(base.projectDir, "generated/source").apply { mkdirs() }
        base.extensions.getByType(org.gradle.api.tasks.SourceSetContainer::class.java)
            .getByName("main")
            .java
            .srcDir(generatedDir)
        plugin.apply(base)
        val stub = base.extensions.getByType(XLintExtension::class.java)
            .nullAwayAnnotator.stubFile.get().asFile
        stub.parentFile.mkdirs()
        stub.writeText("stub")

        val app = child("generatedApp")
        app.pluginManager.apply("java")
        app.dependencies.add("implementation", app.project(":generatedBase"))
        val extension = app.extensions.create("xlint", XLintExtension::class.java)
        val toolClasspath = app.configurations.create("xlintToolClasspath")
        val jars = NullAwayGradleSupport(app, extension, toolClasspath)
            .apply { configure() }
            .stubJars()
            .map { it.canonicalFile }

        assertEquals(
            listOf(stub.canonicalFile),
            jars,
            "empty generated Java source root must still keep upstream module eligible",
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

        assertEquals(
            listOf(baseStub.canonicalFile),
            supportFor(app).stubJars().map { it.canonicalFile },
            "app should see exactly the base stub through bridge",
        )
        assertEquals(
            emptyList<File>(),
            supportFor(isolated).stubJars().map { it.canonicalFile },
            "unrelated sibling must not inherit base stub",
        )
    }
}
