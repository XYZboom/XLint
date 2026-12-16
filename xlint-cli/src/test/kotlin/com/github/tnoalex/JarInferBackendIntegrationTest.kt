package com.github.tnoalex

import com.github.tnoalex.parser.CliCompilerEnvironmentContext
import com.github.tnoalex.specs.KotlinCompilerSpec
import com.intellij.psi.util.PsiTreeUtil
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JarInferNullabilityBackend
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.NullabilityBackendRegistry
import io.github.xyzboom.xlint.analysis.Subject
import io.github.xyzboom.xlint.analysis.nullabilityOf
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.useSiteSession
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

class JarInferBackendIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun jarInferServiceDiscoversClasspathJarAndCachesFacts() {
        val inputJar = compileFixtureJar()
        val inputBytes = Files.readAllBytes(inputJar)
        val cacheDir = tempDir.resolve("cache")
        val sourceDir = Paths.get(resolveTestResources("resources@jarInfer/kotlin"))
        val compilerSpec = KotlinCompilerSpec(
            srcPath = sourceDir,
            classpath = listOf(sourceDir, inputJar),
            jdkHome = Path.of(System.getProperty("java.home")),
            kotlinStdLibPath = File(CharRange::class.java.protectionDomain.codeSource.location.toURI()).toPath(),
            disableCompilerLog = true,
        )
        val options = mapOf(
            "cacheDir" to cacheDir.toString(),
            "package" to "jarfixture",
        )
        CliCompilerEnvironmentContext(compilerSpec).use { env ->
            val backend = NullabilityBackendRegistry.default().create("jar-infer", options, env)
            val maybeNull = Subject.JavaMethod(
                owner = "jarfixture/NullableLib",
                name = "maybeNull",
                descriptor = "()Ljava/lang/String;",
            )
            val use = Subject.JavaMethod(
                owner = "jarfixture/NullableLib",
                name = "use",
                descriptor = "(Ljava/lang/String;)I",
            )
            assertEquals(JavaNullability.NULLABLE, backend.query(maybeNull, Element.Return))
            assertEquals(JavaNullability.NONNULL, backend.query(use, Element.Parameter(0)))
            assertEquals(JavaNullability.UNKNOWN, backend.query(use, Element.Return))
            assertEquals(
                JavaNullability.UNKNOWN,
                backend.query(
                    Subject.JavaMethod("jarfixture/NullableLib", "getText", "()Ljava/lang/String;"),
                    Element.Return
                )
            )

            analyze(env.module) {
                val session = useSiteSession
                val context = XLintContext(session, nullabilityBackend = backend)
                val ktFile = env.ktSourceFiles.single { it.name == "usage.kt" }
                val call = PsiTreeUtil.findChildrenOfType(ktFile, KtCallExpression::class.java)
                    .single { it.calleeExpression?.text == "maybeNull" }
                assertEquals(JavaNullability.NULLABLE, session.nullabilityOf(context, call))
            }

            // A second backend with the same cache directory must reuse the saved output.
            val cachedBackend = NullabilityBackendRegistry.default().create("jar-infer", options, env)
            assertEquals(JavaNullability.NULLABLE, cachedBackend.query(maybeNull, Element.Return))
        }

        val bytesAfter = Files.readAllBytes(inputJar)
        assertTrue(inputBytes.contentEquals(bytesAfter), "JarInfer backend must not modify the input JAR")
        assertTrue(
            Files.walk(cacheDir).use { stream ->
                stream.anyMatch { Files.isRegularFile(it) && it.toString().endsWith(".jar") }
            }
        )
    }

    @Test
    fun jarInferServiceParsesAarAndFallsBackWhenServiceCannotStart() {
        val inputJar = compileFixtureJar()
        val aar = tempDir.resolve("nullable-lib.aar")
        writeAar(aar, inputJar)
        val aarBytes = Files.readAllBytes(aar)
        val backend = JarInferNullabilityBackend(
            options = mapOf("cacheDir" to tempDir.resolve("aar-cache").toString()),
            classpath = listOf(aar),
        )

        assertEquals(
            JavaNullability.NULLABLE,
            backend.query(
                Subject.JavaMethod("jarfixture/NullableLib", "maybeNull", "()Ljava/lang/String;"),
                Element.Return
            )
        )
        assertEquals(
            JavaNullability.NONNULL,
            backend.query(
                Subject.JavaMethod("jarfixture/NullableLib", "use", "(Ljava/lang/String;)I"),
                Element.Parameter(0)
            )
        )
        assertTrue(aarBytes.contentEquals(Files.readAllBytes(aar)), "JarInfer backend must not modify the input AAR")

        val missingJava = JarInferNullabilityBackend(
            options = mapOf(
                "java" to tempDir.resolve("does-not-exist-java").toString(),
                "cacheDir" to tempDir.resolve("missing-cache").toString(),
            ),
            classpath = listOf(inputJar),
        )
        assertEquals(
            JavaNullability.UNKNOWN,
            missingJava.query(
                Subject.JavaMethod("jarfixture/NullableLib", "maybeNull", "()Ljava/lang/String;"),
                Element.Return
            )
        )
    }

    private fun compileFixtureJar(): Path {
        val javaRoot = Paths.get(resolveTestResources("resources@jarInfer/java"))
        val classesDir = tempDir.resolve("classes")
        Files.createDirectories(classesDir)
        val sources = Files.walk(javaRoot).use { paths ->
            paths.filter { Files.isRegularFile(it) && it.toString().endsWith(".java") }
                .map { it.toString() }
                .toList()
        }
        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: error("A JDK is required to compile JarInfer test fixtures")
        val exitCode = compiler.run(
            null,
            null,
            null,
            "-d",
            classesDir.toString(),
            *sources.toTypedArray(),
        )
        assertEquals(0, exitCode, "javac failed for JarInfer fixture")

        val jar = tempDir.resolve("nullable-lib.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { out ->
            Files.walk(classesDir).use { paths ->
                paths.filter { Files.isRegularFile(it) }.forEach { file ->
                    val entryName = classesDir.relativize(file).toString().replace(File.separatorChar, '/')
                    out.putNextEntry(JarEntry(entryName))
                    out.write(Files.readAllBytes(file))
                    out.closeEntry()
                }
            }
        }
        return jar
    }

    private fun writeAar(output: Path, classesJar: Path) {
        java.util.zip.ZipOutputStream(Files.newOutputStream(output)).use { out ->
            out.putNextEntry(JarEntry("AndroidManifest.xml"))
            out.write("<manifest package=\"jarfixture\"/>".toByteArray())
            out.closeEntry()
            out.putNextEntry(JarEntry("classes.jar"))
            out.write(Files.readAllBytes(classesJar))
            out.closeEntry()
        }
    }
}
