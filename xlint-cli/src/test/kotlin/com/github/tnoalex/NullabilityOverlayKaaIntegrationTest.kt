package com.github.tnoalex

import com.github.tnoalex.issues.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyIssue
import com.github.tnoalex.parser.CliCompilerEnvironmentContext
import com.github.tnoalex.processor.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyProcessor
import com.github.tnoalex.runner.FactOrigin
import com.github.tnoalex.runner.NullabilityOverlayBuilder
import com.github.tnoalex.runner.StubFact
import com.github.tnoalex.specs.KotlinCompilerSpec
import io.github.xyzboom.xlint.XLintContext
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.useSiteSession
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtProperty
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.Test

class NullabilityOverlayKaaIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `KAA sees overlay-injected Java nullability without modifying sources`() {
        val javaDir = tempDir.resolve("java/lib")
        Files.createDirectories(javaDir)
        val javaSource = javaDir.resolve("Lib.java")
        Files.writeString(
            javaSource,
            """
            package lib;

            public class Lib {
                public String field = "field";
                public String nonNull() { return "value"; }
                public String nullable() { return null; }
                public void consume(String value) { }
            }
            """.trimIndent(),
        )
        val classesDir = tempDir.resolve("classes")
        Files.createDirectories(classesDir)
        val javac = ToolProvider.getSystemJavaCompiler() ?: error("JDK compiler is required")
        assertTrue(javac.run(null, null, null, "-d", classesDir.toString(), javaSource.toString()) == 0)

        val originalJar = tempDir.resolve("lib-original.jar")
        packDirectory(classesDir, originalJar)
        val facts = listOf(
            StubFact("lib/Lib", "nonNull", "()Ljava/lang/String;", "method", "return", null, "nonNull"),
            StubFact("lib/Lib", "nullable", "()Ljava/lang/String;", "method", "return", null, "nullable"),
            StubFact("lib/Lib", "consume", "(Ljava/lang/String;)V", "method", "parameter", 0, "nonNull"),
            StubFact("lib/Lib", "field", "Ljava/lang/String;", "field", "field", null, "nonNull"),
        )
        val overlayJar = tempDir.resolve("overlay/lib-overlay.jar")
        val buildResult = NullabilityOverlayBuilder.buildJar(originalJar, facts, overlayJar)
        assertTrue(buildResult.annotationsWritten >= 4)

        val kotlinDir = tempDir.resolve("kotlin")
        Files.createDirectories(kotlinDir)
        Files.writeString(
            kotlinDir.resolve("Use.kt"),
            """
            import lib.Lib

            fun sample(lib: Lib) {
                val nonNullResult = lib.nonNull()
                val nullableResult = lib.nullable()
                val fieldValue = lib.field
                val applied = lib.nonNull().apply { }
                val nullableApplied = lib.nullable().apply { }
            }
            """.trimIndent(),
        )
        val jspecifyJar = Path.of(
            org.jspecify.annotations.Nullable::class.java.protectionDomain.codeSource.location.toURI()
        )
        val compilerSpec = KotlinCompilerSpec(
            srcPath = kotlinDir,
            classpath = listOf(kotlinDir, overlayJar, jspecifyJar),
            jdkHome = Path.of(System.getProperty("java.home")),
            kotlinStdLibPath = Path.of(
                CharRange::class.java.protectionDomain.codeSource.location.toURI()
            ),
            disableCompilerLog = true,
        )
        CliCompilerEnvironmentContext(compilerSpec).use { env ->
            analyze(env.module) {
                val session = useSiteSession
                val ktFile = env.ktSourceFiles.single()
                with(session) {
                    val initializers = com.intellij.psi.util.PsiTreeUtil
                        .findChildrenOfType(ktFile, KtProperty::class.java)
                        .associateWith { it.initializer!!.expressionType!! }
                        .entries
                        .associate { it.key.name!! to it.value }
                    assertFalse(isPlatformOrNullable(initializers.getValue("nonNullResult")))
                    assertTrue(initializers.getValue("nullableResult").isMarkedNullable)
                    assertFalse(isPlatformOrNullable(initializers.getValue("fieldValue")))
                    assertFalse(isPlatformOrNullable(initializers.getValue("applied")))
                    assertTrue(initializers.getValue("nullableApplied").isMarkedNullable)
                }
            }
        }
    }

    @Test
    fun `KAA resolves annotated JDK stub jar instead of the JDK module`() {
        val sourceJar = tempDir.resolve("jdk-uri-source.jar")
        val uriBytes = ClassLoader.getSystemResourceAsStream("java/net/URI.class")
            ?.use { it.readAllBytes() } ?: error("java/net/URI.class not found")
        JarOutputStream(Files.newOutputStream(sourceJar)).use { out ->
            val entry = JarEntry("java/net/URI.class")
            entry.time = 0L
            out.putNextEntry(entry)
            out.write(uriBytes)
            out.closeEntry()
        }
        val facts = listOf(
            StubFact("java/net/URI", "getUserInfo", "()Ljava/lang/String;", "method", "return", null, "nullable")
        )
        val overlayJar = tempDir.resolve("jdk-uri-overlay.jar")
        NullabilityOverlayBuilder.buildJar(sourceJar, facts, overlayJar)

        val kotlinDir = tempDir.resolve("kotlin")
        Files.createDirectories(kotlinDir)
        Files.writeString(
            kotlinDir.resolve("UseJdk.kt"),
            """
            fun sample(uri: java.net.URI) {
                val userInfo = uri.userInfo
            }
            """.trimIndent(),
        )
        val jspecifyJar = Path.of(
            org.jspecify.annotations.Nullable::class.java.protectionDomain.codeSource.location.toURI()
        )
        val compilerSpec = KotlinCompilerSpec(
            srcPath = kotlinDir,
            classpath = listOf(kotlinDir, sourceJar, jspecifyJar),
            jdkHome = Path.of(System.getProperty("java.home")),
            kotlinStdLibPath = Path.of(
                CharRange::class.java.protectionDomain.codeSource.location.toURI()
            ),
            disableCompilerLog = true,
            jdkStubJar = overlayJar,
        )
        CliCompilerEnvironmentContext(compilerSpec).use { env ->
            analyze(env.module) {
                val session = useSiteSession
                val ktFile = env.ktSourceFiles.single()
                with(session) {
                    val initializers = com.intellij.psi.util.PsiTreeUtil
                        .findChildrenOfType(ktFile, KtProperty::class.java)
                        .associateWith { it.initializer!!.expressionType!! }
                        .entries
                        .associate { it.key.name!! to it.value }
                    assertTrue(
                        initializers.getValue("userInfo").isMarkedNullable,
                        "expected stub nullability on URI.userInfo, got ${initializers.getValue("userInfo")}",
                    )
                }
            }
        }
    }

    private fun org.jetbrains.kotlin.analysis.api.KaSession.isPlatformOrNullable(type: KaType): Boolean {
        return type.isMarkedNullable || type.hasFlexibleNullability
    }

    @Test
    fun nonNullStubContractsRetainNestedTypeUseAnnotations() {
        val java = tempDir.resolve("Api.java")
        Files.writeString(java, """
            package lib;
            public abstract class Api {
                public static class Loader<T> {}
                public abstract void accept(Loader<@org.jspecify.annotations.Nullable String> loader);
                public abstract java.util.List<@org.jspecify.annotations.NonNull String> load();
            }
        """.trimIndent())
        val jspecify = Path.of(org.jspecify.annotations.Nullable::class.java.protectionDomain.codeSource.location.toURI())
        val classes = Files.createDirectory(tempDir.resolve("classes"))
        val javac = ToolProvider.getSystemJavaCompiler()
        assertEquals(0, javac.run(null, null, null, "-cp", jspecify.toString(), "-d", classes.toString(), java.toString()))
        val original = tempDir.resolve("api.jar")
        packDirectory(classes, original)
        val overlay = tempDir.resolve("stub.jar")
        val facts = listOf(
            StubFact("lib/Api", "accept", "(Llib/Api\$Loader;)V", "method", "parameter", 0, "nonNull", FactOrigin.ANALYSIS),
            StubFact("lib/Api", "load", "()Ljava/util/List;", "method", "return", null, "nonNull", FactOrigin.ANALYSIS),
        )
        assertEquals(facts.size, NullabilityOverlayBuilder.buildJar(original, facts, overlay).annotationsWritten)
        val src = Files.createDirectory(tempDir.resolve("src"))
        Files.writeString(src.resolve("Use.kt"), """
            class Use : lib.Api() {
                override fun accept(loader: lib.Api.Loader<String>) {}
                override fun load(): List<String?> = emptyList()
            }
        """.trimIndent())
        val spec = KotlinCompilerSpec(
            srcPath = src,
            classpath = listOf(src, overlay, jspecify),
            jdkHome = Path.of(System.getProperty("java.home")),
            kotlinStdLibPath = Path.of(CharRange::class.java.protectionDomain.codeSource.location.toURI()),
            disableCompilerLog = true,
        )
        CliCompilerEnvironmentContext(spec).use { env ->
            analyze(env.module) {
                val context = XLintContext(useSiteSession)
                runProcessorOnAllKtFiles(env, context, KotlinInheritJavaNullabilityInconsistencyProcessor())
                val issues = collectIssues<KotlinInheritJavaNullabilityInconsistencyIssue>(context)
                assertEquals(2, issues.size)
                val parameter = issues.single { it.functionName == "accept" }
                assertEquals(0, parameter.parameterIndex)
                assertEquals("parameter", parameter.anchorRole)
                val result = issues.single { it.functionName == "load" }
                assertTrue(result.returnTypeInconsistent)
                assertEquals("return", result.anchorRole)
                assertTrue(issues.all { "[0]" in it.content.orEmpty() })
            }
        }
    }

    private fun packDirectory(classesDir: Path, jarPath: Path) {
        JarOutputStream(Files.newOutputStream(jarPath)).use { out ->
            Files.walk(classesDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.sorted().forEach { file ->
                    val entryName = classesDir.relativize(file).toString().replace('\\', '/')
                    out.putNextEntry(JarEntry(entryName))
                    Files.copy(file, out)
                    out.closeEntry()
                }
            }
        }
    }
}
