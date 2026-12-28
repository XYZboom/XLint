package com.github.tnoalex

import com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformExpressionUsageIssue
import com.github.tnoalex.parser.CliCompilerEnvironmentContext
import com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor
import com.github.tnoalex.runner.NullabilityOverlayBuilder
import com.github.tnoalex.specs.KotlinCompilerSpec
import com.github.tnoalex.runner.StubFact
import io.github.xyzboom.xlint.XLintContext
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.useSiteSession
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtProperty
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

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
                public String platform() { return null; }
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
                val castPlatform = lib.platform() as String
                val castNullable = lib.nullable() as String
                val castNonNull = lib.nonNull() as String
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
                val context = XLintContext(session)
                runProcessorOnAllKtFiles(env, context, UncertainNullablePlatformTypeProcessor())
                val cast = collectIssues<UncertainNullablePlatformExpressionUsageIssue>(context).single()
                assertEquals("lib.platform() as String", cast.content)
                assertEquals("platform", cast.anchor?.name)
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
