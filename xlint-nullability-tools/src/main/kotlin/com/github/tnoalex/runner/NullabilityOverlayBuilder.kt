package com.github.tnoalex.runner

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
 * Builds JSpecify-annotated stub classfiles/JARs from build-time facts.
 *
 * Original archives/directories are treated as read-only. Only copies are
 * written to the requested output path.
 */
object NullabilityOverlayBuilder {
    const val JSPECIFY_NULLABLE = "Lorg/jspecify/annotations/Nullable;"
    const val JSPECIFY_NONNULL = "Lorg/jspecify/annotations/NonNull;"

    /** Bump when annotation injection semantics or bytecode layout change. */
    const val BUILDER_VERSION = "3"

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

    private data class ResolvedFact(
        val value: String,
        val origin: FactOrigin,
    )

    private data class MethodFacts(
        val returns: MutableMap<String, ResolvedFact> = LinkedHashMap(),
        val parameters: MutableMap<Int, ResolvedFact> = LinkedHashMap(),
    )

    private class FactIndex(facts: Collection<StubFact>) {
        val methods = LinkedHashMap<MethodKey, MethodFacts>()
        val fields = LinkedHashMap<FieldKey, ResolvedFact>()
        var inputFacts: Int = 0
            private set
        var rejectedFacts: Int = 0
            private set

        init {
            for (fact in facts) {
                val value = normalizeValue(fact.value)
                if (value == null) {
                    rejectedFacts++
                    continue
                }
                val owner = normalizeOwner(fact.owner)
                if (fact.subjectKind == "field" || fact.elementKind == "field") {
                    if (fact.elementKind != "field") {
                        rejectedFacts++
                        continue
                    }
                    inputFacts++
                    val key = FieldKey(owner, fact.name, fact.descriptor)
                    fields[key] = merge(fields[key], value, fact.origin)
                } else {
                    inputFacts++
                    val key = MethodKey(owner, fact.name, fact.descriptor)
                    val methodFacts = methods.getOrPut(key) { MethodFacts() }
                    when (fact.elementKind) {
                        "return" -> methodFacts.returns["return"] = merge(
                            methodFacts.returns["return"],
                            value,
                            fact.origin,
                        )
                        "parameter" -> {
                            val index = fact.parameterIndex
                            if (index == null || index < 0) {
                                rejectedFacts++
                                continue
                            }
                            methodFacts.parameters[index] = merge(
                                methodFacts.parameters[index],
                                value,
                                fact.origin,
                            )
                        }
                        else -> {
                            rejectedFacts++
                            continue
                        }
                    }
                }
            }
        }
    }

    fun buildJar(
        sourceJar: Path,
        facts: Collection<StubFact>,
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
        return OverlayResult(
            outputPath = outputJar,
            classCount = classCount,
            annotationsWritten = annotationsWritten,
            skippedFacts = facts.size - annotationsWritten,
        )
    }

    /**
     * Annotates an in-memory set of classfiles and writes a standalone stub JAR.
     * Used by library-model conversion: only classes that have facts are emitted.
     */
    fun buildStubJar(
        classes: Map<String, ByteArray>,
        facts: Collection<StubFact>,
        outputJar: Path,
        origin: StubOrigin = StubOrigin.LIBRARY_MODEL,
    ): OverlayResult {
        val index = FactIndex(facts)
        val parent = outputJar.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val temp = Files.createTempFile(parent ?: Path.of("."), outputJar.fileName.toString(), ".tmp")
        var classCount = 0
        var annotationsWritten = 0
        try {
            JarOutputStream(Files.newOutputStream(temp)).use { out ->
                writeOriginMarker(out, origin)
                for ((owner, bytes) in classes.toSortedMap()) {
                    val entry = ZipEntry("$owner.class")
                    entry.time = 0L
                    out.putNextEntry(entry)
                    out.write(transformClass(bytes, index) { annotationsWritten++ })
                    out.closeEntry()
                    classCount++
                }
            }
            Files.move(temp, outputJar, StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            Files.deleteIfExists(temp)
            throw t
        }
        return OverlayResult(
            outputPath = outputJar,
            classCount = classCount,
            annotationsWritten = annotationsWritten,
            skippedFacts = facts.size - annotationsWritten,
        )
    }

    /**
     * Packages already-annotated compiled classes into a stub JAR. Used for
     * project Java and dependency-source analysis, where NullAwayAnnotator has
     * already produced annotated classfiles in its work copy.
     */
    fun packAnnotatedClasses(
        classDirs: List<Path>,
        outputJar: Path,
        origin: StubOrigin = StubOrigin.ANALYSIS,
    ): OverlayResult {
        val parent = outputJar.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val temp = Files.createTempFile(parent ?: Path.of("."), outputJar.fileName.toString(), ".tmp")
        var classCount = 0
        try {
            JarOutputStream(Files.newOutputStream(temp)).use { out ->
                writeOriginMarker(out, origin)
                val entries = sortedMapOf<String, Path>()
                for (dir in classDirs) {
                    if (!Files.isDirectory(dir)) continue
                    Files.walk(dir).use { stream ->
                        stream.filter { Files.isRegularFile(it) }
                            .forEach { file ->
                                val relative = dir.relativize(file).toString().replace('\\', '/')
                                entries.putIfAbsent(relative, file)
                            }
                    }
                }
                for ((name, file) in entries) {
                    if (name.endsWith(".class")) classCount++
                    val entry = ZipEntry(name)
                    entry.time = 0L
                    out.putNextEntry(entry)
                    out.write(Files.readAllBytes(file))
                    out.closeEntry()
                }
            }
            Files.move(temp, outputJar, StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            Files.deleteIfExists(temp)
            throw t
        }
        return OverlayResult(outputJar, classCount, 0, 0)
    }

    fun buildAar(
        sourceAar: Path,
        facts: Collection<StubFact>,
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

    fun buildClassesDir(
        sourceClassesDir: Path,
        facts: Collection<StubFact>,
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

    private fun writeOriginMarker(out: JarOutputStream, origin: StubOrigin) {
        val entry = ZipEntry(StubOrigin.MARKER_ENTRY)
        entry.time = 0L
        out.putNextEntry(entry)
        out.write((origin.marker + "\n").toByteArray(Charsets.UTF_8))
        out.closeEntry()
    }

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
        val existing by lazy(LazyThreadSafetyMode.NONE) { ClassFileNullability.read(bytes) }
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
                    if (fact == null || Type.getType(descriptor).sort in PRIMITIVE_SORTS) {
                        return base
                    }
                    if (!shouldInject(existing.field(name, descriptor), fact.value)) return base
                    return object : FieldVisitor(Opcodes.ASM9, base) {
                        override fun visitEnd() {
                            super.visitTypeAnnotation(
                                TypeReference.newTypeReference(TypeReference.FIELD).value,
                                null,
                                annotationDescriptor(fact.value),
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
                            val returnFact = methodFacts.returns["return"]
                            if (returnFact != null &&
                                Type.getReturnType(descriptor).sort !in PRIMITIVE_SORTS &&
                                shouldInject(
                                    existing.methodReturn(name, descriptor),
                                    returnFact.value,
                                )
                            ) {
                                super.visitTypeAnnotation(
                                    TypeReference.newTypeReference(TypeReference.METHOD_RETURN).value,
                                    null,
                                    annotationDescriptor(returnFact.value),
                                    false,
                                )?.visitEnd()
                                onAnnotationWritten()
                            }
                            val argumentTypes = Type.getArgumentTypes(descriptor)
                            for ((parameterIndex, fact) in methodFacts.parameters) {
                                val argumentType = argumentTypes.getOrNull(parameterIndex) ?: continue
                                if (argumentType.sort in PRIMITIVE_SORTS) continue
                                if (!shouldInject(
                                        existing.methodParameter(name, descriptor, parameterIndex),
                                        fact.value,
                                    )
                                ) {
                                    continue
                                }
                                super.visitTypeAnnotation(
                                    TypeReference.newFormalParameterReference(parameterIndex).value,
                                    null,
                                    annotationDescriptor(fact.value),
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

    private fun shouldInject(existing: List<NullabilityAnnotation>, value: String): Boolean {
        // Original explicit nullability annotations win: never add a conflicting
        // JSpecify annotation when the original classfile already disagrees.
        if (existing.any { it.value != value }) return false
        // Do not duplicate an identical JSpecify annotation already present.
        // Other equivalent annotations (e.g. android.annotation) still receive
        // the JSpecify copy so KAA sees the same nullability.
        val descriptor = annotationDescriptor(value)
        return existing.none { it.descriptor == descriptor }
    }

    private fun normalizeValue(value: String): String? = when (value) {
        "nullable" -> "nullable"
        "nonNull" -> "nonNull"
        else -> null
    }

    private fun annotationDescriptor(value: String): String = when (value) {
        "nullable" -> JSPECIFY_NULLABLE
        "nonNull" -> JSPECIFY_NONNULL
        else -> error("UNKNOWN must not be annotated")
    }

    private fun merge(
        existing: ResolvedFact?,
        incomingValue: String,
        incomingOrigin: FactOrigin,
    ): ResolvedFact {
        if (existing == null) return ResolvedFact(incomingValue, incomingOrigin)
        if (incomingOrigin.priority > existing.origin.priority) {
            return ResolvedFact(incomingValue, incomingOrigin)
        }
        if (incomingOrigin.priority < existing.origin.priority) return existing
        if (existing.value == "unknown") return existing
        if (existing.value == incomingValue) return existing
        return ResolvedFact("unknown", existing.origin)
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
