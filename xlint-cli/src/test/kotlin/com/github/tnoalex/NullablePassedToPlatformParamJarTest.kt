package com.github.tnoalex

import com.github.tnoalex.issues.kotlin.withJava.NullablePassedToPlatformParamIssue
import com.github.tnoalex.parser.CliCompilerEnvironmentContext
import com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor
import com.github.tnoalex.specs.KotlinCompilerSpec
import io.github.xyzboom.xlint.XLintContext
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.useSiteSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Comparator
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

class NullablePassedToPlatformParamJarTest {
    @Test
    fun kotlinCallToJavaMethodFromJarReportsIssueWithoutDecompilingClassFile() {
        val javaSource = Paths.get(
            resolveTestResources("resources@nullableJar/java/lib/Lib.java")
        )
        val classesDir = Files.createTempDirectory("xlint-nullable-jar-classes")
        val jarDir = Files.createTempDirectory("xlint-nullable-jar")
        val jarPath = jarDir.resolve("lib.jar")
        try {
            val compiler = ToolProvider.getSystemJavaCompiler()
                ?: error("A JDK compiler is required for this integration test")
            val exitCode = compiler.run(
                null,
                null,
                null,
                "-d",
                classesDir.toString(),
                javaSource.toString(),
            )
            assertEquals(0, exitCode, "javac failed to compile the fixture Java source")

            JarOutputStream(Files.newOutputStream(jarPath)).use { out ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.forEach { file ->
                        val entryName = classesDir.relativize(file)
                            .toString()
                            .replace(File.separatorChar, '/')
                        out.putNextEntry(JarEntry(entryName))
                        Files.copy(file, out)
                        out.closeEntry()
                    }
                }
            }

            val sourceDir = Paths.get(resolveTestResources("resources@nullableJar/kotlin"))
            val compilerSpec = KotlinCompilerSpec(
                srcPath = sourceDir,
                classpath = listOf(sourceDir, jarPath),
                jdkHome = Path.of(System.getProperty("java.home")),
                kotlinStdLibPath = File(CharRange::class.java.protectionDomain.codeSource.location.toURI()).toPath(),
                disableCompilerLog = true,
            )
            CliCompilerEnvironmentContext(compilerSpec).use { env ->
                analyze(env.module) {
                    val context = XLintContext(useSiteSession)
                    val processor = UncertainNullablePlatformTypeProcessor()
                    for (ktFile in env.ktSourceFiles) {
                        with(context) {
                            processor.process(ktFile)
                        }
                    }
                    val issues = context.issues.filterIsInstance<NullablePassedToPlatformParamIssue>()
                    assertEquals(
                        1,
                        issues.size,
                        "Expected a NullablePassedToPlatformParamIssue for the JAR Java method",
                    )
                    // The Java method is compiled bytecode, not local source, so
                    // safeStartLine must fall back to 0 instead of trying to
                    // obtain a document for the class file.
                    assertEquals(0, issues.single().calledFunctionStartLine)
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
