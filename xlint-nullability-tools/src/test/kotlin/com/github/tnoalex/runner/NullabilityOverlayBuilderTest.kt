package com.github.tnoalex.runner

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.TypeReference
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.ZipFile

class NullabilityOverlayBuilderTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `original nullable annotation wins over conflicting nonNull fact`() {
        val sourceJar = classJar(
            "original.jar",
            returnAnnotation = "Lorg/jspecify/annotations/Nullable;",
            visible = true,
            typeUse = true,
        )
        val outputJar = tempDir.resolve("out.jar")
        val result = NullabilityOverlayBuilder.buildJar(
            sourceJar,
            listOf(fact("nonNull")),
            outputJar,
        )

        assertEquals(0, result.annotationsWritten)
        val annotations = returnAnnotations(outputJar, "dep/Lib")
        assertEquals(listOf("Lorg/jspecify/annotations/Nullable;"), annotations)
    }

    @Test
    fun `does not duplicate an identical original JSpecify annotation`() {
        val sourceJar = classJar(
            "original-same.jar",
            returnAnnotation = NullabilityOverlayBuilder.JSPECIFY_NULLABLE,
            visible = true,
            typeUse = true,
        )
        val outputJar = tempDir.resolve("out-same.jar")
        val result = NullabilityOverlayBuilder.buildJar(
            sourceJar,
            listOf(fact("nullable")),
            outputJar,
        )

        assertEquals(0, result.annotationsWritten)
        assertEquals(
            listOf(NullabilityOverlayBuilder.JSPECIFY_NULLABLE),
            returnAnnotations(outputJar, "dep/Lib"),
        )
    }

    @Test
    fun `original nullable annotations on field and parameter also win`() {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "dep/Lib", null, "java/lang/Object", null)
        val field = writer.visitField(
            Opcodes.ACC_PUBLIC,
            "field",
            "Ljava/lang/String;",
            null,
            null,
        )
        field.visitTypeAnnotation(
            TypeReference.newTypeReference(TypeReference.FIELD).value,
            null,
            NullabilityOverlayBuilder.JSPECIFY_NULLABLE,
            true,
        ).visitEnd()
        field.visitEnd()
        val method = writer.visitMethod(
            Opcodes.ACC_PUBLIC,
            "consume",
            "(Ljava/lang/String;)V",
            null,
            null,
        )
        method.visitTypeAnnotation(
            TypeReference.newFormalParameterReference(0).value,
            null,
            NullabilityOverlayBuilder.JSPECIFY_NULLABLE,
            true,
        ).visitEnd()
        method.visitCode()
        method.visitInsn(Opcodes.RETURN)
        method.visitMaxs(0, 2)
        method.visitEnd()
        writer.visitEnd()
        val sourceJar = tempDir.resolve("original-field-param.jar")
        JarOutputStream(Files.newOutputStream(sourceJar)).use { out ->
            val entry = JarEntry("dep/Lib.class")
            entry.time = 0L
            out.putNextEntry(entry)
            out.write(writer.toByteArray())
            out.closeEntry()
        }

        val outputJar = tempDir.resolve("out-field-param.jar")
        val result = NullabilityOverlayBuilder.buildJar(
            sourceJar,
            listOf(
                StubFact("dep/Lib", "field", "Ljava/lang/String;", "field", "field", null, "nonNull"),
                StubFact(
                    "dep/Lib",
                    "consume",
                    "(Ljava/lang/String;)V",
                    "method",
                    "parameter",
                    0,
                    "nonNull",
                ),
            ),
            outputJar,
        )

        assertEquals(0, result.annotationsWritten)
    }

    @Test
    fun `equivalent original Android annotation still receives JSpecify copy`() {
        val sourceJar = classJar(
            "original-android.jar",
            returnAnnotation = "Landroid/annotation/NonNull;",
            visible = false,
            typeUse = false,
        )
        val outputJar = tempDir.resolve("out-android.jar")
        val result = NullabilityOverlayBuilder.buildJar(
            sourceJar,
            listOf(fact("nonNull")),
            outputJar,
        )

        assertEquals(1, result.annotationsWritten)
        val annotations = returnAnnotations(outputJar, "dep/Lib")
        assertTrue(annotations.contains("Landroid/annotation/NonNull;"))
        assertTrue(annotations.contains(NullabilityOverlayBuilder.JSPECIFY_NONNULL))
    }

    @Test
    fun `analysis fact overrides hardcoded model fact`() {
        val sourceJar = classJar(
            "original-analysis.jar",
            returnAnnotation = null,
            visible = true,
            typeUse = true,
        )
        val outputJar = tempDir.resolve("out-analysis.jar")
        val result = NullabilityOverlayBuilder.buildJar(
            sourceJar,
            listOf(
                fact("nullable", FactOrigin.HARDCODED_MODEL),
                fact("nonNull", FactOrigin.ANALYSIS),
            ),
            outputJar,
        )

        assertEquals(1, result.annotationsWritten)
        assertEquals(
            listOf(NullabilityOverlayBuilder.JSPECIFY_NONNULL),
            returnAnnotations(outputJar, "dep/Lib"),
        )
    }

    private fun fact(value: String, origin: FactOrigin = FactOrigin.UNKNOWN): StubFact =
        StubFact(
            "dep/Lib",
            "value",
            "()Ljava/lang/String;",
            "method",
            "return",
            null,
            value,
            origin,
        )

    private fun classJar(
        name: String,
        returnAnnotation: String?,
        visible: Boolean,
        typeUse: Boolean,
    ): Path {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "dep/Lib", null, "java/lang/Object", null)
        val method = writer.visitMethod(
            Opcodes.ACC_PUBLIC,
            "value",
            "()Ljava/lang/String;",
            null,
            null,
        )
        val annotation = returnAnnotation?.let { descriptor ->
            if (typeUse) {
                method.visitTypeAnnotation(
                    TypeReference.newTypeReference(TypeReference.METHOD_RETURN).value,
                    null,
                    descriptor,
                    visible,
                )
            } else {
                method.visitAnnotation(descriptor, visible)
            }
        }
        annotation?.visitEnd()
        method.visitCode()
        method.visitLdcInsn("value")
        method.visitInsn(Opcodes.ARETURN)
        method.visitMaxs(1, 1)
        method.visitEnd()
        writer.visitEnd()

        val path = tempDir.resolve(name)
        JarOutputStream(Files.newOutputStream(path)).use { out ->
            val entry = JarEntry("dep/Lib.class")
            entry.time = 0L
            out.putNextEntry(entry)
            out.write(writer.toByteArray())
            out.closeEntry()
        }
        return path
    }

    private fun returnAnnotations(jar: Path, owner: String): List<String> {
        val bytes = ZipFile(jar.toFile()).use { zip ->
            zip.getInputStream(zip.getEntry("$owner.class")).use { it.readAllBytes() }
        }
        val result = ArrayList<String>()
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor? {
                    if (name != "value") return null
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(
                            descriptor: String,
                            visible: Boolean,
                        ): AnnotationVisitor? {
                            result.add(descriptor)
                            return null
                        }

                        override fun visitTypeAnnotation(
                            typeRef: Int,
                            typePath: org.objectweb.asm.TypePath?,
                            descriptor: String,
                            visible: Boolean,
                        ): AnnotationVisitor? {
                            if (TypeReference(typeRef).sort == TypeReference.METHOD_RETURN) {
                                result.add(descriptor)
                            }
                            return null
                        }
                    }
                }
            },
            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
        return result
    }
}
