package com.github.tnoalex.runner

import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.NullabilityFact
import io.github.xyzboom.xlint.analysis.NullabilitySnapshot
import io.github.xyzboom.xlint.analysis.NULLABILITY_PROPERTY
import io.github.xyzboom.xlint.analysis.Subject
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.TypeReference
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Builds an annotated overlay of Java class files from a nullability snapshot.
 *
 * The original archives/directories are treated as read-only. Only a copy is
 * written to [outputPath]. Facts are injected as JSpecify declaration/type-use
 * annotations on method returns, method parameters, and fields so that Kotlin
 * Analysis API consumers see real nullable/non-null Java types without XLint
 * maintaining a second Kotlin propagation engine.
 *
 * Facts that cannot be matched to a class/member, primitive descriptors, void
 * returns, or conflicting facts are left unannotated and reported in
 * [OverlayResult.skippedFacts].
 */
object NullabilityOverlayBuilder {
    const val JSPECIFY_NULLABLE = "Lorg/jspecify/annotations/Nullable;"
    const val JSPECIFY_NONNULL = "Lorg/jspecify/annotations/NonNull;"

    /** Bump when annotation injection semantics or bytecode layout change. */
    const val BUILDER_VERSION = "1"

    private const val AAR_CLASSES_JAR = "classes.jar"

    private data class AarEntry(
        val name: String,
        val isDirectory: Boolean,
        val bytes: ByteArray?,
    )

    data class OverlayResult(
        val outputPath: Path,
        val classCount: Int,
        val annotationsWritten: Int,
        val skippedFacts: Int,
    )

    private data class MethodKey(val owner: String, val name: String, val descriptor: String)

    private data class FieldKey(val owner: String, val name: String, val descriptor: String)

    private data class MethodFacts(
        val returns: MutableMap<Element, JavaNullability> = LinkedHashMap(),
        val parameters: MutableMap<Int, JavaNullability> = LinkedHashMap(),
    )

    private class FactIndex(facts: Collection<NullabilityFact>) {
        val methods = LinkedHashMap<MethodKey, MethodFacts>()
        val fields = LinkedHashMap<FieldKey, JavaNullability>()
        var inputFacts: Int = 0
            private set
        var rejectedFacts: Int = 0
            private set

        init {
            for (fact in facts) {
                if (fact.property != NULLABILITY_PROPERTY) {
                    rejectedFacts++
                    continue
                }
                if (fact.value == JavaNullability.UNKNOWN) {
                    rejectedFacts++
                    continue
                }
                inputFacts++
                when (val subject = fact.subject) {
                    is Subject.JavaMethod -> {
                        if (fact.element == Element.Field) {
                            rejectedFacts++
                            continue
                        }
                        val key = MethodKey(
                            owner = normalizeOwner(subject.owner),
                            name = subject.name,
                            descriptor = subject.descriptor,
                        )
                        val methodFacts = methods.getOrPut(key) { MethodFacts() }
                        when (val element = fact.element) {
                            Element.Return -> {
                                methodFacts.returns[element] = merge(
                                    methodFacts.returns[element],
                                    fact.value,
                                )
                            }

                            is Element.Parameter -> {
                                methodFacts.parameters[element.index] = merge(
                                    methodFacts.parameters[element.index],
                                    fact.value,
                                )
                            }

                            Element.Field -> error("handled above")
                        }
                    }

                    is Subject.JavaField -> {
                        if (fact.element != Element.Field) {
                            rejectedFacts++
                            continue
                        }
                        val key = FieldKey(
                            owner = normalizeOwner(subject.owner),
                            name = subject.name,
                            descriptor = subject.descriptor,
                        )
                        fields[key] = merge(fields[key], fact.value)
                    }

                    is Subject.Position -> {
                        rejectedFacts++
                        continue
                    }
                }
            }
        }

        fun expectedFactCount(): Int {
            val methodCount = methods.values.sumOf { method ->
                method.returns.count { it.value != JavaNullability.UNKNOWN } +
                    method.parameters.count { it.value != JavaNullability.UNKNOWN }
            }
            val fieldCount = fields.values.count { it != JavaNullability.UNKNOWN }
            return methodCount + fieldCount
        }
    }

    fun buildJar(
        sourceJar: Path,
        facts: Collection<NullabilityFact>,
        outputJar: Path,
    ): OverlayResult {
        require(Files.isRegularFile(sourceJar)) { "Source jar does not exist: $sourceJar" }
        val index = FactIndex(facts)
        val parent = outputJar.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val temp = Files.createTempFile(parent ?: Path.of("."), outputJar.fileName.toString(), ".tmp")
        var classCount = 0
        var annotationsWritten = 0
        try {
            JarOutputStream(Files.newOutputStream(temp)).use { out ->
                ZipFile(sourceJar.toFile()).use { zip ->
                    val entries = zip.entries().toList().sortedBy { it.name }
                    for (entry in entries) {
                        if (entry.isDirectory) {
                            out.putNextEntry(ZipEntry(entry.name))
                            out.closeEntry()
                            continue
                        }
                        val bytes = zip.getInputStream(entry).use { it.readAllBytes() }
                        val transformed = if (entry.name.endsWith(".class")) {
                            classCount++
                            transformClass(bytes, index) { annotationsWritten++ }
                        } else {
                            bytes
                        }
                        out.putNextEntry(ZipEntry(entry.name))
                        out.write(transformed)
                        out.closeEntry()
                    }
                }
            }
            Files.move(temp, outputJar, StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            Files.deleteIfExists(temp)
            throw t
        }
        val result = OverlayResult(
            outputPath = outputJar,
            classCount = classCount,
            annotationsWritten = annotationsWritten,
            skippedFacts = facts.size - annotationsWritten,
        )
        return result
    }

    fun buildJar(
        sourceJar: Path,
        snapshot: NullabilitySnapshot,
        outputJar: Path,
    ): OverlayResult = buildJar(sourceJar, snapshot.facts, outputJar)

    /**
     * Builds an annotated overlay of an Android AAR. Every entry except
     * `classes.jar` is copied byte-for-byte; `classes.jar` is rebuilt with
     * injected JSpecify annotations. An AAR without `classes.jar` is copied
     * unchanged and reports zero annotations written.
     */
    fun buildAar(
        sourceAar: Path,
        facts: Collection<NullabilityFact>,
        outputAar: Path,
    ): OverlayResult {
        require(Files.isRegularFile(sourceAar)) { "Source aar does not exist: $sourceAar" }
        require(
            sourceAar.toAbsolutePath().normalize() != outputAar.toAbsolutePath().normalize(),
        ) { "Output aar must not overwrite source aar: $sourceAar" }
        val parent = outputAar.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val workDir = Files.createTempDirectory(parent ?: Path.of("."), ".overlay-aar-")
        var classCount = 0
        var annotationsWritten = 0
        try {
            val entries = ZipFile(sourceAar.toFile()).use { zip ->
                zip.entries().toList().map { entry ->
                    val bytes = if (entry.isDirectory) {
                        null
                    } else {
                        zip.getInputStream(entry).use { it.readAllBytes() }
                    }
                    AarEntry(entry.name, entry.isDirectory, bytes)
                }
            }
            val sourceClassesJar = entries.firstOrNull {
                !it.isDirectory && it.name == AAR_CLASSES_JAR
            }
            val transformedClassesJar = if (sourceClassesJar != null) {
                val classesIn = workDir.resolve("classes-in.jar")
                val classesOut = workDir.resolve("classes-out.jar")
                Files.write(classesIn, sourceClassesJar.bytes!!)
                val innerResult = buildJar(classesIn, facts, classesOut)
                classCount = innerResult.classCount
                annotationsWritten = innerResult.annotationsWritten
                Files.readAllBytes(classesOut)
            } else {
                null
            }
            val tempAar = workDir.resolve("overlay.aar")
            if (transformedClassesJar == null) {
                Files.copy(sourceAar, tempAar, StandardCopyOption.REPLACE_EXISTING)
            } else {
                ZipOutputStream(Files.newOutputStream(tempAar)).use { out ->
                    for (entry in entries) {
                        out.putNextEntry(ZipEntry(entry.name))
                        val bytes = if (!entry.isDirectory && entry.name == AAR_CLASSES_JAR) {
                            transformedClassesJar
                        } else {
                            entry.bytes
                        }
                        if (bytes != null) out.write(bytes)
                        out.closeEntry()
                    }
                }
            }
            Files.move(tempAar, outputAar, StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            deleteRecursively(workDir)
            throw t
        }
        deleteRecursively(workDir)
        return OverlayResult(
            outputPath = outputAar,
            classCount = classCount,
            annotationsWritten = annotationsWritten,
            skippedFacts = facts.size - annotationsWritten,
        )
    }

    fun buildAar(
        sourceAar: Path,
        snapshot: NullabilitySnapshot,
        outputAar: Path,
    ): OverlayResult = buildAar(sourceAar, snapshot.facts, outputAar)

    fun buildClassesDir(
        sourceClassesDir: Path,
        facts: Collection<NullabilityFact>,
        outputClassesDir: Path,
    ): OverlayResult {
        require(Files.isDirectory(sourceClassesDir)) {
            "Source classes directory does not exist: $sourceClassesDir"
        }
        val index = FactIndex(facts)
        Files.createDirectories(outputClassesDir)
        var classCount = 0
        var annotationsWritten = 0
        Files.walk(sourceClassesDir).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .sorted()
                .forEach { source ->
                    val relative = sourceClassesDir.relativize(source)
                    val target = outputClassesDir.resolve(relative)
                    target.parent?.let(Files::createDirectories)
                    if (source.fileName.toString().endsWith(".class")) {
                        classCount++
                        val transformed = transformClass(
                            Files.readAllBytes(source),
                            index,
                        ) { annotationsWritten++ }
                        Files.write(target, transformed)
                    } else {
                        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
        }
        return OverlayResult(
            outputPath = outputClassesDir,
            classCount = classCount,
            annotationsWritten = annotationsWritten,
            skippedFacts = facts.size - annotationsWritten,
        )
    }

    fun buildClassesDir(
        sourceClassesDir: Path,
        snapshot: NullabilitySnapshot,
        outputClassesDir: Path,
    ): OverlayResult = buildClassesDir(sourceClassesDir, snapshot.facts, outputClassesDir)

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private fun transformClass(
        bytes: ByteArray,
        index: FactIndex,
        onAnnotationWritten: () -> Unit,
    ): ByteArray {
        val reader = ClassReader(bytes)
        val writer = ClassWriter(reader, 0)
        reader.accept(
            object : ClassVisitor(Opcodes.ASM9, writer) {
                private var owner: String = ""

                override fun visit(
                    version: Int,
                    access: Int,
                    name: String,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    owner = name
                    super.visit(version, access, name, signature, superName, interfaces)
                }

                override fun visitField(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor? {
                    val base = super.visitField(access, name, descriptor, signature, value) ?: return null
                    val fact = index.fields[FieldKey(owner, name, descriptor)]
                    if (fact == null || fact == JavaNullability.UNKNOWN || Type.getType(descriptor).sort in PRIMITIVE_SORTS) {
                        return base
                    }
                    return object : FieldVisitor(Opcodes.ASM9, base) {
                        override fun visitEnd() {
                            super.visitTypeAnnotation(
                                TypeReference.newTypeReference(TypeReference.FIELD).value,
                                null,
                                annotationDescriptor(fact),
                                false,
                            )?.visitEnd()
                            onAnnotationWritten()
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
                ): MethodVisitor? {
                    val base = super.visitMethod(access, name, descriptor, signature, exceptions) ?: return null
                    val methodFacts = index.methods[MethodKey(owner, name, descriptor)] ?: return base
                    return object : MethodVisitor(Opcodes.ASM9, base) {
                        override fun visitEnd() {
                            val returnFact = methodFacts.returns[Element.Return]
                            if (returnFact != null &&
                                returnFact != JavaNullability.UNKNOWN &&
                                Type.getReturnType(descriptor).sort !in PRIMITIVE_SORTS
                            ) {
                                super.visitTypeAnnotation(
                                    TypeReference.newTypeReference(TypeReference.METHOD_RETURN).value,
                                    null,
                                    annotationDescriptor(returnFact),
                                    false,
                                )?.visitEnd()
                                onAnnotationWritten()
                            }
                            val argumentTypes = Type.getArgumentTypes(descriptor)
                            for ((parameterIndex, fact) in methodFacts.parameters) {
                                if (fact == JavaNullability.UNKNOWN) continue
                                val argumentType = argumentTypes.getOrNull(parameterIndex) ?: continue
                                if (argumentType.sort in PRIMITIVE_SORTS) continue
                                super.visitTypeAnnotation(
                                    TypeReference.newFormalParameterReference(parameterIndex).value,
                                    null,
                                    annotationDescriptor(fact),
                                    false,
                                )?.visitEnd()
                                onAnnotationWritten()
                            }
                            super.visitEnd()
                        }
                    }
                }
            },
            ClassReader.SKIP_DEBUG,
        )
        return writer.toByteArray()
    }

    private fun annotationDescriptor(value: JavaNullability): String {
        return when (value) {
            JavaNullability.NULLABLE -> JSPECIFY_NULLABLE
            JavaNullability.NONNULL -> JSPECIFY_NONNULL
            JavaNullability.UNKNOWN -> error("UNKNOWN must not be annotated")
        }
    }

    private fun merge(existing: JavaNullability?, incoming: JavaNullability): JavaNullability {
        if (existing == null) return incoming
        if (existing == JavaNullability.UNKNOWN) return JavaNullability.UNKNOWN
        if (existing == incoming) return existing
        // Contradictory facts stay conflicted even if a later fact repeats an
        // earlier value; the result must not depend on input order.
        return JavaNullability.UNKNOWN
    }

    private fun normalizeOwner(owner: String): String {
        var value = owner.trim()
        if (value.startsWith("L") && value.endsWith(";")) {
            value = value.substring(1, value.length - 1)
        }
        return value.replace('.', '/')
    }

    private val PRIMITIVE_SORTS = setOf(
        Type.BOOLEAN,
        Type.BYTE,
        Type.SHORT,
        Type.INT,
        Type.LONG,
        Type.FLOAT,
        Type.DOUBLE,
        Type.CHAR,
        Type.VOID,
    )
}
