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
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import java.util.zip.ZipFile

class JarInferBackendIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun jarInferBackendDiscoversClasspathJarAndCachesFacts() {
        val (inputJar, annotatedJar) = compileFixtureJar()
        val inputBytes = Files.readAllBytes(inputJar)
        val argsLog = tempDir.resolve("jar-infer-args.log")
        val executable = fakeJarInferExecutable(annotatedJar, argsLog)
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
            "executable" to executable.toString(),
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
            assertEquals(JavaNullability.UNKNOWN, backend.query(
                Subject.JavaMethod("jarfixture/NullableLib", "getText", "()Ljava/lang/String;"),
                Element.Return
            ))
            assertEquals(
                JavaNullability.NULLABLE,
                backend.query(
                    Subject.JavaField("jarfixture/NullableLib", "textField", "Ljava/lang/String;"),
                    Element.Field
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
        val lines = Files.readAllLines(argsLog)
        assertEquals(1, lines.size, "The cached annotated JAR should avoid a second JarInfer run")
        assertTrue(lines.single().contains("-b"))
        assertTrue(lines.single().contains("-i"))
        assertTrue(lines.single().contains("-o"))
        assertTrue(lines.single().contains("-p jarfixture"))
    }

    @Test
    fun jarInferBackendParsesAnnotatedAarAndFallsBackWhenToolIsMissing() {
        val (inputJar, annotatedJar) = compileFixtureJar()
        val aar = tempDir.resolve("nullable-lib.aar")
        writeAar(aar, annotatedJar)
        val aarBytes = Files.readAllBytes(aar)
        val argsLog = tempDir.resolve("aar-infer-args.log")
        val executable = fakeJarInferExecutable(aar, argsLog)
        val backend = JarInferNullabilityBackend(
            options = mapOf(
                "executable" to executable.toString(),
                "cacheDir" to tempDir.resolve("aar-cache").toString(),
            ),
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

        val missingToolBackend = JarInferNullabilityBackend(
            options = mapOf(
                "executable" to tempDir.resolve("does-not-exist").toString(),
                "cacheDir" to tempDir.resolve("missing-cache").toString(),
            ),
            classpath = listOf(inputJar),
        )
        assertEquals(
            JavaNullability.UNKNOWN,
            missingToolBackend.query(
                Subject.JavaMethod("jarfixture/NullableLib", "maybeNull", "()Ljava/lang/String;"),
                Element.Return
            )
        )
        assertTrue(aarBytes.contentEquals(Files.readAllBytes(aar)), "JarInfer backend must not modify the input AAR")
        assertEquals(1, Files.readAllLines(argsLog).size)
    }

    private fun compileFixtureJar(): Pair<Path, Path> {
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

        val inputJar = tempDir.resolve("nullable-lib.jar")
        writeJarFromDirectory(classesDir, inputJar)
        val annotatedJar = tempDir.resolve("nullable-lib-annotated.jar")
        writeAnnotatedJar(inputJar, annotatedJar)
        return inputJar to annotatedJar
    }

    private fun writeJarFromDirectory(classesDir: Path, jar: Path) {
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
    }

    private fun writeAnnotatedJar(inputJar: Path, outputJar: Path) {
        ZipFile(inputJar.toFile()).use { zip ->
            JarOutputStream(Files.newOutputStream(outputJar)).use { out ->
                for (entry in zip.entries()) {
                    out.putNextEntry(JarEntry(entry.name))
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    if (entry.name == "jarfixture/NullableLib.class") {
                        out.write(annotateNullableLib(bytes))
                    } else {
                        out.write(bytes)
                    }
                    out.closeEntry()
                }
            }
        }
    }

    private fun annotateNullableLib(bytes: ByteArray): ByteArray {
        val reader = ClassReader(bytes)
        val writer = ClassWriter(0)
        reader.accept(
            object : ClassVisitor(Opcodes.ASM9, writer) {
                override fun visitField(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor {
                    val delegate = super.visitField(access, name, descriptor, signature, value)
                    if (name != "textField") return delegate
                    return object : FieldVisitor(Opcodes.ASM9, delegate) {
                        override fun visitEnd() {
                            super.visitAnnotation("Ljavax/annotation/Nullable;", true)?.visitEnd()
                            super.visitEnd()
                        }
                    }
                }

                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor {
                    val delegate = super.visitMethod(access, name, descriptor, signature, exceptions)
                    return when {
                        name == "maybeNull" && descriptor == "()Ljava/lang/String;" ->
                            object : MethodVisitor(Opcodes.ASM9, delegate) {
                                override fun visitCode() {
                                    super.visitAnnotation("Ljavax/annotation/Nullable;", true)?.visitEnd()
                                    super.visitCode()
                                }
                            }

                        name == "use" && descriptor == "(Ljava/lang/String;)I" ->
                            object : MethodVisitor(Opcodes.ASM9, delegate) {
                                override fun visitCode() {
                                    super.visitParameterAnnotation(
                                        0,
                                        "Ljavax/annotation/Nonnull;",
                                        true
                                    )?.visitEnd()
                                    super.visitCode()
                                }
                            }

                        else -> delegate
                    }
                }
            },
            0,
        )
        return writer.toByteArray()
    }

    private fun writeAar(output: Path, annotatedJar: Path) {
        java.util.zip.ZipOutputStream(Files.newOutputStream(output)).use { out ->
            out.putNextEntry(JarEntry("AndroidManifest.xml"))
            out.write("<manifest package=\"jarfixture\"/>".toByteArray())
            out.closeEntry()
            out.putNextEntry(JarEntry("classes.jar"))
            out.write(Files.readAllBytes(annotatedJar))
            out.closeEntry()
        }
    }

    private fun fakeJarInferExecutable(annotatedArchive: Path, argsLog: Path): Path {
        val script = tempDir.resolve("fake-jar-infer.sh")
        val content = """
            #!/bin/sh
            args="${'$'}*"
            out=""
            while [ "${'$'}#" -gt 0 ]; do
              case "${'$'}1" in
                -o) out="${'$'}2"; shift 2 ;;
                *) shift ;;
              esac
            done
            cp '${annotatedArchive.toAbsolutePath()}' "${'$'}out"
            printf '%s\n' "${'$'}args" >> '${argsLog.toAbsolutePath()}'
        """.trimIndent()
        Files.writeString(script, content + "\n")
        assertTrue(script.toFile().setExecutable(true))
        return script
    }
}
