package com.github.tnoalex.runner

import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.NullabilityFact
import io.github.xyzboom.xlint.analysis.NullabilitySnapshot
import io.github.xyzboom.xlint.analysis.Subject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.TypePath
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class NullabilityOverlayAarAndCacheTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `buildAar transforms inner classes jar and preserves all other entries`() {
        val classesJar = tempDir.resolve("inner-classes.jar")
        writeClassesJar(classesJar)
        val sourceAar = tempDir.resolve("lib.aar")
        val manifestBytes = "<manifest package=\"lib\" />".toByteArray()
        val stringsBytes = "<resources><string name=\"x\">y</string></resources>".toByteArray()
        val rBytes = "int string x 0x7f010001\n".toByteArray()
        writeAar(
            sourceAar,
            linkedMapOf(
                "AndroidManifest.xml" to manifestBytes,
                "classes.jar" to Files.readAllBytes(classesJar),
                "res/values/strings.xml" to stringsBytes,
                "R.txt" to rBytes,
            ),
        )
        val originalHash = sha256(sourceAar)
        val facts = listOf(
            methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.NULLABLE),
            fieldFact("field", "Ljava/lang/String;", JavaNullability.NONNULL),
            NullabilityFact(
                Subject.JavaMethod("lib/Missing", "missing", "()V"),
                Element.Return,
                value = JavaNullability.NULLABLE,
            ),
        )
        val outputAar = tempDir.resolve("out/lib-overlay.aar")

        val result = NullabilityOverlayBuilder.buildAar(sourceAar, facts, outputAar)

        assertEquals(originalHash, sha256(sourceAar), "source AAR must stay byte-for-byte untouched")
        assertEquals(1, result.classCount)
        assertEquals(2, result.annotationsWritten)
        assertEquals(1, result.skippedFacts)
        assertTrue(Files.isRegularFile(outputAar))

        ZipFile(outputAar.toFile()).use { zip ->
            val names = zip.entries().toList().map { it.name }.toSet()
            assertEquals(
                setOf("AndroidManifest.xml", "classes.jar", "res/values/strings.xml", "R.txt"),
                names,
            )
            assertTrue(zip.getInputStream(zip.getEntry("AndroidManifest.xml")).use { it.readAllBytes() }.contentEquals(manifestBytes))
            assertTrue(zip.getInputStream(zip.getEntry("res/values/strings.xml")).use { it.readAllBytes() }.contentEquals(stringsBytes))
            assertTrue(zip.getInputStream(zip.getEntry("R.txt")).use { it.readAllBytes() }.contentEquals(rBytes))
            val innerJarBytes = zip.getInputStream(zip.getEntry("classes.jar")).use { it.readAllBytes() }
            assertFalse(innerJarBytes.contentEquals(Files.readAllBytes(classesJar)))
            val classBytes = readClassBytesFromJar(innerJarBytes, "lib/Lib.class")
            val descriptors = collectTypeAnnotationDescriptors(classBytes)
            assertTrue(NullabilityOverlayBuilder.JSPECIFY_NULLABLE in descriptors, "got $descriptors")
            assertTrue(NullabilityOverlayBuilder.JSPECIFY_NONNULL in descriptors, "got $descriptors")
        }
    }

    @Test
    fun `buildAar copies AAR without classes jar unchanged and writes zero annotations`() {
        val sourceAar = tempDir.resolve("no-classes.aar")
        val manifestBytes = "<manifest package=\"lib\" />".toByteArray()
        val resourceBytes = "resource".toByteArray()
        writeAar(
            sourceAar,
            linkedMapOf(
                "AndroidManifest.xml" to manifestBytes,
                "res/raw/data.bin" to resourceBytes,
            ),
        )
        val originalHash = sha256(sourceAar)
        val facts = listOf(
            methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.NULLABLE),
        )
        val outputAar = tempDir.resolve("out/no-classes-overlay.aar")

        val result = NullabilityOverlayBuilder.buildAar(sourceAar, facts, outputAar)

        assertEquals(originalHash, sha256(sourceAar))
        assertEquals(originalHash, sha256(outputAar), "AAR without classes.jar must be copied byte-for-byte")
        assertEquals(0, result.classCount)
        assertEquals(0, result.annotationsWritten)
        assertEquals(1, result.skippedFacts)
        ZipFile(outputAar.toFile()).use { zip ->
            assertEquals(setOf("AndroidManifest.xml", "res/raw/data.bin"), zip.entries().toList().map { it.name }.toSet())
            assertTrue(zip.getInputStream(zip.getEntry("AndroidManifest.xml")).use { it.readAllBytes() }.contentEquals(manifestBytes))
            assertTrue(zip.getInputStream(zip.getEntry("res/raw/data.bin")).use { it.readAllBytes() }.contentEquals(resourceBytes))
        }
    }

    @Test
    fun `overlay cache hits after first build and keeps entries additive`() {
        val sourceJar = tempDir.resolve("lib.jar")
        writeClassesJar(sourceJar)
        val originalHash = sha256(sourceJar)
        val cache = NullabilityOverlayCache(tempDir.resolve("cache"))
        val facts = listOf(
            methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.NULLABLE),
            fieldFact("field", "Ljava/lang/String;", JavaNullability.NONNULL),
        )

        val first = cache.buildJar(sourceJar, facts)
        assertFalse(first.cacheHit)
        assertEquals(2, first.annotationsWritten)
        assertEquals(0, first.skippedFacts)
        assertTrue(Files.isRegularFile(first.overlayPath))
        val firstHash = sha256(first.overlayPath)

        val second = cache.buildJar(sourceJar, facts)
        assertTrue(second.cacheHit)
        assertEquals(first.overlayPath, second.overlayPath)
        assertEquals(first.fingerprint, second.fingerprint)
        assertEquals(first.annotationsWritten, second.annotationsWritten)
        assertEquals(first.skippedFacts, second.skippedFacts)
        assertEquals(firstHash, sha256(first.overlayPath))
        assertEquals(originalHash, sha256(sourceJar))

        val snapshotHit = cache.buildJar(sourceJar, NullabilitySnapshot(facts = facts))
        assertTrue(snapshotHit.cacheHit)
        assertEquals(first.overlayPath, snapshotHit.overlayPath)

        val otherFacts = listOf(
            fieldFact("field", "Ljava/lang/String;", JavaNullability.NONNULL),
        )
        val other = cache.buildJar(sourceJar, otherFacts)
        assertFalse(other.cacheHit)
        assertNotEquals(first.overlayPath, other.overlayPath)
        assertEquals(1, other.annotationsWritten)
        assertTrue(Files.isRegularFile(other.overlayPath))

        // Earlier entry must remain untouched after adding a new entry.
        assertTrue(Files.isRegularFile(first.overlayPath))
        assertEquals(firstHash, sha256(first.overlayPath))
        assertTrue(cache.buildJar(sourceJar, facts).cacheHit)
        assertEquals(originalHash, sha256(sourceJar))
    }

    @Test
    fun `overlay cache rebuilds a corrupt published entry`() {
        val sourceJar = tempDir.resolve("lib.jar")
        writeClassesJar(sourceJar)
        val cacheDir = tempDir.resolve("cache-corrupt")
        val cache = NullabilityOverlayCache(cacheDir)
        val facts = listOf(
            methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.NULLABLE),
        )

        val first = cache.buildJar(sourceJar, facts)
        assertFalse(first.cacheHit)
        Files.deleteIfExists(first.overlayPath.parent.resolve("metadata.txt"))

        val rebuilt = cache.buildJar(sourceJar, facts)
        assertFalse(rebuilt.cacheHit)
        assertEquals(first.fingerprint, rebuilt.fingerprint)
        assertTrue(Files.isRegularFile(rebuilt.overlayPath))
        assertTrue(cache.buildJar(sourceJar, facts).cacheHit)
    }

    @Test
    fun `overlay cache supports class directories with hit and miss`() {
        val classesDir = tempDir.resolve("classes")
        Files.createDirectories(classesDir.resolve("lib"))
        val classFile = classesDir.resolve("lib/Lib.class")
        Files.write(classFile, buildLibClassBytes())
        val originalBytes = Files.readAllBytes(classFile)
        val cache = NullabilityOverlayCache(tempDir.resolve("cache-dir"))
        val facts = listOf(
            methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.NULLABLE),
        )

        val first = cache.buildClassesDir(classesDir, facts)
        assertFalse(first.cacheHit)
        assertEquals(1, first.annotationsWritten)
        assertTrue(Files.isDirectory(first.overlayPath))
        val overlayClass = first.overlayPath.resolve("lib/Lib.class")
        assertTrue(NullabilityOverlayBuilder.JSPECIFY_NULLABLE in collectTypeAnnotationDescriptors(Files.readAllBytes(overlayClass)))

        val second = cache.buildClassesDir(classesDir, facts)
        assertTrue(second.cacheHit)
        assertEquals(first.overlayPath, second.overlayPath)
        assertEquals(first.fingerprint, second.fingerprint)
        assertTrue(Files.readAllBytes(classFile).contentEquals(originalBytes))

        val other = cache.buildClassesDir(
            classesDir,
            listOf(fieldFact("field", "Ljava/lang/String;", JavaNullability.NONNULL)),
        )
        assertFalse(other.cacheHit)
        assertNotEquals(first.overlayPath, other.overlayPath)
        assertTrue(Files.readAllBytes(overlayClass).let {
            NullabilityOverlayBuilder.JSPECIFY_NULLABLE in collectTypeAnnotationDescriptors(it)
        })
    }

    @Test
    fun `overlay cache supports AAR sources`() {
        val classesJar = tempDir.resolve("aar-classes.jar")
        writeClassesJar(classesJar)
        val sourceAar = tempDir.resolve("lib.aar")
        writeAar(
            sourceAar,
            linkedMapOf(
                "AndroidManifest.xml" to "<manifest />".toByteArray(),
                "classes.jar" to Files.readAllBytes(classesJar),
            ),
        )
        val originalHash = sha256(sourceAar)
        val cache = NullabilityOverlayCache(tempDir.resolve("cache-aar"))
        val facts = listOf(methodFact("nullable", "()Ljava/lang/String;", Element.Return, JavaNullability.NULLABLE))

        val first = cache.buildAar(sourceAar, facts)
        assertFalse(first.cacheHit)
        assertEquals(1, first.annotationsWritten)
        val second = cache.buildAar(sourceAar, NullabilitySnapshot(facts = facts))
        assertTrue(second.cacheHit)
        assertEquals(first.overlayPath, second.overlayPath)
        assertEquals(originalHash, sha256(sourceAar))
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

    private fun buildLibClassBytes(): ByteArray {
        val writer = ClassWriter(0)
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

    private fun writeClassesJar(path: Path) {
        Files.createDirectories(path.toAbsolutePath().parent)
        JarOutputStream(Files.newOutputStream(path)).use { out ->
            out.putNextEntry(JarEntry("lib/Lib.class"))
            out.write(buildLibClassBytes())
            out.closeEntry()
        }
    }

    private fun writeAar(path: Path, entries: Map<String, ByteArray>) {
        Files.createDirectories(path.toAbsolutePath().parent)
        ZipOutputStream(Files.newOutputStream(path)).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
    }

    private fun readClassBytesFromJar(jarBytes: ByteArray, className: String): ByteArray {
        ZipInputStream(jarBytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == className) return zip.readAllBytes()
                zip.closeEntry()
            }
        }
        error("Class $className not found in jar")
    }

    private fun collectTypeAnnotationDescriptors(classBytes: ByteArray): Set<String> {
        val descriptors = LinkedHashSet<String>()
        ClassReader(classBytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                    descriptors += descriptor
                    return null
                }

                override fun visitField(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor = object : FieldVisitor(Opcodes.ASM9) {
                    override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                        descriptors += descriptor
                        return null
                    }

                    override fun visitTypeAnnotation(
                        typeRef: Int,
                        typePath: TypePath?,
                        descriptor: String,
                        visible: Boolean,
                    ): AnnotationVisitor? {
                        descriptors += descriptor
                        return null
                    }
                }

                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor = object : MethodVisitor(Opcodes.ASM9) {
                    override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                        descriptors += descriptor
                        return null
                    }

                    override fun visitTypeAnnotation(
                        typeRef: Int,
                        typePath: TypePath?,
                        descriptor: String,
                        visible: Boolean,
                    ): AnnotationVisitor? {
                        descriptors += descriptor
                        return null
                    }
                }
            },
            0,
        )
        return descriptors
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
