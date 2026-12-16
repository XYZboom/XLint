package com.github.tnoalex

import com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformExpressionUsageIssue
import com.github.tnoalex.parser.CliCompilerEnvironmentContext
import com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor
import com.github.tnoalex.specs.KotlinCompilerSpec
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.JavaNullabilityModel
import io.github.xyzboom.xlint.analysis.JavaNullabilityScope
import io.github.xyzboom.xlint.analysis.NullabilityBackend
import io.github.xyzboom.xlint.analysis.ScopedNullabilityBackend
import io.github.xyzboom.xlint.analysis.Subject
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.useSiteSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Comparator
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

class JarClasspathIntegrationTest {
    private class RecordingBackend(
        private val target: Subject,
        private val answer: JavaNullability,
    ) : NullabilityBackend {
        val queries = ArrayList<Pair<Subject, Element>>()

        override fun snapshot(): JavaNullabilityModel = JavaNullabilityModel.EMPTY

        override fun query(subject: Subject, element: Element): JavaNullability {
            queries.add(subject to element)
            return if (subject == target && element == Element.Return) answer else JavaNullability.UNKNOWN
        }
    }

    @Test
    fun localJavaSourceCompiledToJarIsAnalyzedFromExistingClasspath() {
        val javaSource = Paths.get(
            resolveTestResources("resources@jarClasspath/java/jarfixture/JavaLib.java")
        )
        val classesDir = Files.createTempDirectory("xlint-jar-classes")
        val jarDir = Files.createTempDirectory("xlint-jar")
        val jarPath = jarDir.resolve("fixture.jar")
        try {
            val compiler = ToolProvider.getSystemJavaCompiler()
                ?: error("A JDK compiler is required for this integration test")
            val exitCode = compiler.run(null, null, null, "-d", classesDir.toString(), javaSource.toString())
            assertEquals(0, exitCode, "javac failed to compile the fixture Java source")

            JarOutputStream(Files.newOutputStream(jarPath)).use { out ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.forEach { file ->
                        val entryName = classesDir.relativize(file).toString().replace(File.separatorChar, '/')
                        out.putNextEntry(JarEntry(entryName))
                        Files.copy(file, out)
                        out.closeEntry()
                    }
                }
            }

            val sourceDir = Paths.get(resolveTestResources("resources@jarClasspath/kotlin"))
            val compilerSpec = KotlinCompilerSpec(
                srcPath = sourceDir,
                classpath = listOf(sourceDir, jarPath),
                jdkHome = Path.of(System.getProperty("java.home")),
                kotlinStdLibPath = File(CharRange::class.java.protectionDomain.codeSource.location.toURI()).toPath(),
                disableCompilerLog = true,
            )
            val target = Subject.JavaMethod(
                owner = "jarfixture/JavaLib",
                name = "getName",
                descriptor = "()Ljava/lang/String;",
            )
            val jarBackend = RecordingBackend(target, JavaNullability.NONNULL)
            val scopedBackend = ScopedNullabilityBackend(
                defaultBackend = RecordingBackend(target, JavaNullability.UNKNOWN),
                scopedBackends = mapOf(JavaNullabilityScope.JAR to jarBackend),
            )
            CliCompilerEnvironmentContext(compilerSpec).use { env ->
                assertTrue(env.classpath.contains(jarPath))
                analyze(env.module) {
                    val context = XLintContext(useSiteSession, nullabilityBackend = scopedBackend)
                    val processor = UncertainNullablePlatformTypeProcessor()
                    for (ktFile in env.ktSourceFiles) {
                        with(context) {
                            processor.process(ktFile)
                        }
                    }
                    val issues = context.issues.filterIsInstance<UncertainNullablePlatformExpressionUsageIssue>()
                    assertTrue(
                        issues.isEmpty(),
                        "The JAR getter returns a non-null literal, so a NONNULL analysis answer " +
                            "must suppress the platform-type issue"
                    )
                    assertTrue(
                        jarBackend.queries.contains(target to Element.Return),
                        "Expected the jar-scoped backend to be queried for JavaLib.getName()"
                    )
                }
            }
        } finally {
            Files.walk(jarDir).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
            Files.walk(classesDir).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }
}
