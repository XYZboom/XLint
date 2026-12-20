package com.github.tnoalex.runner

import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.NullabilityFact
import io.github.xyzboom.xlint.analysis.Subject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.TypePath
import org.objectweb.asm.TypeReference
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

class NullabilityOverlayBuilderTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `injects JSpecify annotations into a copied jar without touching the original`() {
        val sourceDir = tempDir.resolve("java/lib")
        Files.createDirectories(sourceDir)
        val javaSource = sourceDir.resolve("Lib.java")
        Files.writeString(
            javaSource,
            """
            package lib;

            public class Lib {
                public String field = "field";
                public String nonNull() { return "value"; }
                public String nullable() { return null; }
                public void consume(String value) { }
                public void consumeTwo(String first, String second) { }
            }
            """.trimIndent(),
        )
        val classesDir = tempDir.resolve("classes")
        Files.createDirectories(classesDir)
        val javac = ToolProvider.getSystemJavaCompiler() ?: error("JDK compiler is required")
        assertEquals(0, javac.run(null, null, null, "-d", classesDir.toString(), javaSource.toString()))

        val originalJar = tempDir.resolve("lib-original.jar")
        packDirectory(classesDir, originalJar)
        val originalHash = sha256(originalJar)
        val overlayJar = tempDir.resolve("overlay/lib-overlay.jar")

        val facts = listOf(
            methodFact("nonNull", "()Ljava/lang/String;", Element.Return, JavaNullability.NONNULL),
            methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.NULLABLE),
            methodFact("consume", "(Ljava/lang/String;)V", Element.Parameter(0), JavaNullability.NONNULL),
            methodFact("consumeTwo", "(Ljava/lang/String;Ljava/lang/String;)V", Element.Parameter(1), JavaNullability.NULLABLE),
            fieldFact("field", "Ljava/lang/String;", JavaNullability.NONNULL),
            // Unmatched and unknown facts must be skipped conservatively.
            NullabilityFact(
                Subject.JavaMethod("lib/Missing", "missing", "()V"),
                Element.Return,
                value = JavaNullability.NULLABLE,
            ),
            methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.UNKNOWN),
        )

        val result = NullabilityOverlayBuilder.buildJar(originalJar, facts, overlayJar)

        assertEquals(originalHash, sha256(originalJar), "source jar must remain byte-for-byte untouched")
        assertTrue(Files.isRegularFile(overlayJar))
        assertEquals(5, result.annotationsWritten)
        assertEquals(2, result.skippedFacts)

        val annotations = collectJarTypeAnnotations(overlayJar)
        assertTrue(
            AnnotationKey("lib/Lib", "nullable", "()Ljava/lang/String;", TypeReference.METHOD_RETURN, 0, NullabilityOverlayBuilder.JSPECIFY_NULLABLE) in annotations,
            "nullable return should receive @Nullable; got $annotations",
        )
        assertTrue(
            AnnotationKey("lib/Lib", "nonNull", "()Ljava/lang/String;", TypeReference.METHOD_RETURN, 0, NullabilityOverlayBuilder.JSPECIFY_NONNULL) in annotations,
        )
        assertTrue(
            AnnotationKey("lib/Lib", "consume", "(Ljava/lang/String;)V", TypeReference.METHOD_FORMAL_PARAMETER, 0, NullabilityOverlayBuilder.JSPECIFY_NONNULL) in annotations,
        )
        assertTrue(
            AnnotationKey("lib/Lib", "consumeTwo", "(Ljava/lang/String;Ljava/lang/String;)V", TypeReference.METHOD_FORMAL_PARAMETER, 1, NullabilityOverlayBuilder.JSPECIFY_NULLABLE) in annotations,
        )
        assertTrue(
            AnnotationKey("lib/Lib", "field", "Ljava/lang/String;", TypeReference.FIELD, 0, NullabilityOverlayBuilder.JSPECIFY_NONNULL) in annotations,
        )
        assertFalse(annotations.any { it.owner == "lib/Missing" })
    }

    @Test
    fun `builds an overlay class directory`() {
        val classesDir = tempDir.resolve("classes")
        Files.createDirectories(classesDir.resolve("lib"))
        // Minimal valid class file with one method returning String and one String field.
        val classBytes = buildClassWithMethodAndField()
        val classFile = classesDir.resolve("lib/Lib.class")
        Files.write(classFile, classBytes)
        val outputDir = tempDir.resolve("overlay-classes")
        val facts = listOf(
            methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.NULLABLE),
            fieldFact("field", "Ljava/lang/String;", JavaNullability.NONNULL),
        )

        val result = NullabilityOverlayBuilder.buildClassesDir(classesDir, facts, outputDir)

        assertEquals(2, result.annotationsWritten)
        assertTrue(
            AnnotationKey("lib/Lib", "nullable", "()Ljava/lang/String;", TypeReference.METHOD_RETURN, 0, NullabilityOverlayBuilder.JSPECIFY_NULLABLE) in
                collectClassFileTypeAnnotations(outputDir.resolve("lib/Lib.class")),
        )
        assertTrue(
            AnnotationKey("lib/Lib", "field", "Ljava/lang/String;", TypeReference.FIELD, 0, NullabilityOverlayBuilder.JSPECIFY_NONNULL) in
                collectClassFileTypeAnnotations(outputDir.resolve("lib/Lib.class")),
        )
        assertTrue(Files.readAllBytes(classFile).contentEquals(classBytes), "source class must be untouched")
    }

    @Test
    fun `conflicting facts are order independent`() {
        val classesDir = tempDir.resolve("conflict-classes")
        Files.createDirectories(classesDir.resolve("lib"))
        Files.write(classesDir.resolve("lib/Lib.class"), buildClassWithMethodAndField())
        val nullable = methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.NULLABLE)
        val nonNull = methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.NONNULL)

        val first = NullabilityOverlayBuilder.buildClassesDir(
            classesDir,
            listOf(nullable, nonNull, nullable),
            tempDir.resolve("conflict-out-1"),
        )
        val second = NullabilityOverlayBuilder.buildClassesDir(
            classesDir,
            listOf(nullable, nullable, nonNull),
            tempDir.resolve("conflict-out-2"),
        )

        assertEquals(0, first.annotationsWritten)
        assertEquals(0, second.annotationsWritten)
        assertEquals(first.skippedFacts, second.skippedFacts)
        assertEquals(
            collectClassFileTypeAnnotations(tempDir.resolve("conflict-out-1/lib/Lib.class")),
            collectClassFileTypeAnnotations(tempDir.resolve("conflict-out-2/lib/Lib.class")),
        )
    }

    private fun methodFact(
        name: String,
        descriptor: String,
        element: Element,
        value: JavaNullability,
    ): NullabilityFact = NullabilityFact(
        Subject.JavaMethod("lib/Lib", name, descriptor),
        element,
        value = value,
    )

    private fun fieldFact(
        name: String,
        descriptor: String,
        value: JavaNullability,
    ): NullabilityFact = NullabilityFact(
        Subject.JavaField("lib/Lib", name, descriptor),
        Element.Field,
        value = value,
    )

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

    private fun buildClassWithMethodAndField(): ByteArray {
        val writer = org.objectweb.asm.ClassWriter(0)
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "lib/Lib", null, "java/lang/Object", null)
        writer.visitField(Opcodes.ACC_PUBLIC, "field", "Ljava/lang/String;", null, null)?.visitEnd()
        writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null).apply {
            visitCode()
            visitVarInsn(Opcodes.ALOAD, 0)
            visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false)
            visitInsn(Opcodes.RETURN)
            visitMaxs(1, 1)
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_PUBLIC, "nullable", "()Ljava/lang/String;", null, null).apply {
            visitCode()
            visitInsn(Opcodes.ACONST_NULL)
            visitInsn(Opcodes.ARETURN)
            visitMaxs(1, 1)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun collectJarTypeAnnotations(jarPath: Path): Set<AnnotationKey> {
        val result = LinkedHashSet<AnnotationKey>()
        JarFile(jarPath.toFile()).use { jar ->
            val entries = jar.entries().toList().filter { it.name.endsWith(".class") }
            for (entry in entries) {
                val bytes = jar.getInputStream(entry).use { it.readAllBytes() }
                collectTypeAnnotations(bytes, result)
            }
        }
        return result
    }

    private fun collectClassFileTypeAnnotations(classFile: Path): Set<AnnotationKey> {
        val result = LinkedHashSet<AnnotationKey>()
        collectTypeAnnotations(Files.readAllBytes(classFile), result)
        return result
    }

    private fun collectTypeAnnotations(bytes: ByteArray, result: MutableSet<AnnotationKey>) {
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                private var owner = ""
                private var memberName = ""
                private var memberDescriptor = ""

                override fun visit(
                    version: Int,
                    access: Int,
                    name: String,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    owner = name
                }

                override fun visitField(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor {
                    memberName = name
                    memberDescriptor = descriptor
                    return object : FieldVisitor(Opcodes.ASM9) {
                        override fun visitTypeAnnotation(
                            typeRef: Int,
                            typePath: TypePath?,
                            descriptor: String,
                            visible: Boolean,
                        ): AnnotationVisitor? {
                            result += AnnotationKey(
                                owner,
                                memberName,
                                memberDescriptor,
                                TypeReference(typeRef).sort,
                                0,
                                descriptor,
                            )
                            return null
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
                    memberName = name
                    memberDescriptor = descriptor
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitTypeAnnotation(
                            typeRef: Int,
                            typePath: TypePath?,
                            descriptor: String,
                            visible: Boolean,
                        ): AnnotationVisitor? {
                            val kind = TypeReference(typeRef).sort
                            val index = if (kind == TypeReference.METHOD_FORMAL_PARAMETER) {
                                TypeReference(typeRef).formalParameterIndex
                            } else {
                                0
                            }
                            result += AnnotationKey(owner, memberName, memberDescriptor, kind, index, descriptor)
                            return null
                        }
                    }
                }
            },
            0,
        )
    }

    private data class AnnotationKey(
        val owner: String,
        val name: String,
        val descriptor: String,
        val typeRef: Int,
        val index: Int,
        val annotation: String,
    )

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
