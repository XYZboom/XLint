package com.github.tnoalex.runner

import com.google.gson.JsonObject
import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.NullabilityFact
import io.github.xyzboom.xlint.analysis.NullabilitySnapshot
import io.github.xyzboom.xlint.analysis.NullabilitySnapshotJson
import io.github.xyzboom.xlint.analysis.Subject
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.TypePath
import org.objectweb.asm.TypeReference
import java.io.File

/**
 * Converts NullAwayAnnotator results into the XAP snapshot JSON consumed by
 * the Gradle-only `nullaway` backend.
 *
 * NullAway uses a non-null-by-default convention. For every class recorded as
 * analyzed by AnnotatorScanner (`class_records.tsv`), this converter emits:
 *
 * - `nullable` for explicit/injected `@Nullable` annotations;
 * - `nonNull` for explicit `@NonNull` annotations and for unannotated
 *   non-primitive elements (NullAway's default convention);
 * - no fact for elements annotated with `@NullUnmarked` or
 *   `@SuppressWarnings("NullAway")`, because Annotator could not prove them.
 *
 * Without scanner metadata, only explicit annotations are converted; this is
 * kept for standalone use and backwards-compatible tests.
 */
object NullAwayAnnotatorSnapshotConverter {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 2) {
            System.err.println(
                "usage: NullAwayAnnotatorSnapshotConverter <output.json> " +
                    "[--analyzed-classes <class_records.tsv>]... <classesDir>..."
            )
            kotlin.system.exitProcess(2)
        }
        val output = File(args[0])
        val classDirs = ArrayList<File>()
        val analyzedClassFiles = ArrayList<File>()
        var index = 1
        while (index < args.size) {
            when (args[index]) {
                "--analyzed-classes" -> {
                    index++
                    if (index >= args.size) {
                        System.err.println("--analyzed-classes requires a file path")
                        kotlin.system.exitProcess(2)
                    }
                    analyzedClassFiles.add(File(args[index]))
                }
                else -> classDirs.add(File(args[index]))
            }
            index++
        }
        val missingAnalyzedFile = analyzedClassFiles.firstOrNull { !it.isFile }
        if (missingAnalyzedFile != null) {
            System.err.println(
                "--analyzed-classes file does not exist: ${missingAnalyzedFile.absolutePath}"
            )
            kotlin.system.exitProcess(2)
        }
        val analyzedClasses: Set<String>? = if (analyzedClassFiles.isNotEmpty()) {
            readAnalyzedClasses(analyzedClassFiles).also { classes ->
                if (classes.isEmpty()) {
                    System.err.println(
                        "--analyzed-classes metadata is empty: " +
                            analyzedClassFiles.joinToString { it.absolutePath }
                    )
                    kotlin.system.exitProcess(1)
                }
            }
        } else {
            null
        }
        val result = convert(classDirs, analyzedClasses)
        if (result.classCount == 0) {
            System.err.println(
                "XLint NullAwayAnnotator snapshot: no compiled Java classes found; " +
                    "check the target build command and annotated classes directories"
            )
            kotlin.system.exitProcess(1)
        }
        output.parentFile?.mkdirs()
        output.writeText(NullabilitySnapshotJson.encodeToString(result.toSnapshot()))
        println(
            "XLint NullAwayAnnotator snapshot: ${result.facts.size} facts " +
                "from ${result.classCount} classes" +
                (if (analyzedClasses?.isNotEmpty() == true) {
                    ", ${analyzedClasses.size} analyzed"
                } else {
                    ""
                }) +
                " -> ${output.absolutePath}"
        )
    }

    fun readAnalyzedClasses(files: List<File>): Set<String> {
        val result = LinkedHashSet<String>()
        for (file in files) {
            if (!file.isFile) continue
            file.useLines { lines ->
                lines.drop(1).forEach { line ->
                    val name = line.substringBefore('\t').trim()
                    if (name.isNotEmpty()) {
                        result.add(name.replace('.', '/'))
                    }
                }
            }
        }
        return result
    }

    fun convert(
        classDirs: List<File>,
        analyzedClasses: Set<String>? = null,
    ): ConversionResult {
        val facts = LinkedHashMap<String, Fact>()
        var classCount = 0
        for (dir in classDirs) {
            if (!dir.exists()) continue
            dir.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".class") }
                .forEach { classFile ->
                    classCount++
                    scanClass(classFile, facts, analyzedClasses)
                }
        }
        return ConversionResult(classCount, facts.values.sortedWith(FACT_ORDER))
    }

    private fun scanClass(
        classFile: File,
        facts: MutableMap<String, Fact>,
        analyzedClasses: Set<String>?,
    ) {
        val metadataMode = analyzedClasses != null
        val reader = ClassReader(classFile.readBytes())
        reader.accept(
            object : ClassVisitor(Opcodes.ASM9) {
                private var owner: String = ""
                private var skipClass = false
                private var classNullUnmarked = false
                private var classSuppressed = false

                override fun visit(
                    version: Int,
                    access: Int,
                    name: String,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    owner = name
                    skipClass = if (analyzedClasses != null) name !in analyzedClasses else false
                }

                override fun visitAnnotation(
                    descriptor: String,
                    visible: Boolean,
                ): AnnotationVisitor? {
                    if (isNullUnmarked(descriptor)) {
                        classNullUnmarked = true
                    }
                    if (isSuppressWarnings(descriptor)) {
                        return SuppressWarningsVisitor { classSuppressed = true }
                    }
                    return null
                }

                override fun visitField(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor? {
                    if (metadataMode && (skipClass || classNullUnmarked || classSuppressed)) return null
                    val fieldOwner = owner
                    val fieldName = name
                    val fieldDescriptor = descriptor
                    var fieldValue: String? = null
                    var fieldNullUnmarked = false
                    var fieldSuppressed = false
                    return object : FieldVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(
                            descriptor: String,
                            visible: Boolean,
                        ): AnnotationVisitor? {
                            classify(descriptor)?.let { fieldValue = mergeValue(fieldValue, it) }
                            if (isNullUnmarked(descriptor)) fieldNullUnmarked = true
                            if (isSuppressWarnings(descriptor)) {
                                return SuppressWarningsVisitor { fieldSuppressed = true }
                            }
                            return null
                        }

                        override fun visitTypeAnnotation(
                            typeRef: Int,
                            typePath: TypePath?,
                            descriptor: String,
                            visible: Boolean,
                        ): AnnotationVisitor? {
                            if (typePath == null || typePath.toString().isEmpty()) {
                                classify(descriptor)?.let { fieldValue = mergeValue(fieldValue, it) }
                                if (isNullUnmarked(descriptor)) fieldNullUnmarked = true
                            }
                            return null
                        }

                        override fun visitEnd() {
                            if (metadataMode && (fieldNullUnmarked || fieldSuppressed)) return
                            if (isPrimitiveOrVoid(fieldDescriptor)) return
                            val resolved = if (metadataMode) fieldValue ?: "nonNull" else fieldValue ?: return
                            record(
                                facts,
                                Fact(
                                    fieldOwner,
                                    fieldName,
                                    fieldDescriptor,
                                    "field",
                                    "field",
                                    null,
                                    resolved,
                                ),
                            )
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
                    if (metadataMode && (skipClass || classNullUnmarked || classSuppressed)) return null
                    val methodOwner = owner
                    val methodName = name
                    val methodDescriptor = descriptor
                    val methodIsConstructor = methodName == "<init>"
                    val methodReturnType = Type.getReturnType(methodDescriptor)
                    val methodArgTypes = Type.getArgumentTypes(methodDescriptor)
                    var returnValue: String? = null
                    val paramValues = HashMap<Int, String?>()
                    val paramNullUnmarked = HashSet<Int>()
                    var methodNullUnmarked = false
                    var methodSuppressed = false

                    fun mergeParam(index: Int, value: String) {
                        paramValues[index] = mergeValue(paramValues[index], value)
                    }

                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(
                            descriptor: String,
                            visible: Boolean,
                        ): AnnotationVisitor? {
                            classify(descriptor)?.let { returnValue = mergeValue(returnValue, it) }
                            if (isNullUnmarked(descriptor)) methodNullUnmarked = true
                            if (isSuppressWarnings(descriptor)) {
                                return SuppressWarningsVisitor { methodSuppressed = true }
                            }
                            return null
                        }

                        override fun visitParameterAnnotation(
                            parameter: Int,
                            descriptor: String,
                            visible: Boolean,
                        ): AnnotationVisitor? {
                            classify(descriptor)?.let { mergeParam(parameter, it) }
                            if (isNullUnmarked(descriptor)) paramNullUnmarked.add(parameter)
                            if (isSuppressWarnings(descriptor)) {
                                return SuppressWarningsVisitor { paramNullUnmarked.add(parameter) }
                            }
                            return null
                        }

                        override fun visitTypeAnnotation(
                            typeRef: Int,
                            typePath: TypePath?,
                            descriptor: String,
                            visible: Boolean,
                        ): AnnotationVisitor? {
                            if (typePath == null || typePath.toString().isEmpty()) {
                                val reference = TypeReference.newTypeReference(typeRef)
                                classify(descriptor)?.let { value ->
                                    when (reference.sort) {
                                        TypeReference.METHOD_RETURN ->
                                            returnValue = mergeValue(returnValue, value)
                                        TypeReference.METHOD_FORMAL_PARAMETER ->
                                            mergeParam(reference.formalParameterIndex, value)
                                    }
                                }
                                if (isNullUnmarked(descriptor)) {
                                    when (reference.sort) {
                                        TypeReference.METHOD_RETURN -> methodNullUnmarked = true
                                        TypeReference.METHOD_FORMAL_PARAMETER ->
                                            paramNullUnmarked.add(reference.formalParameterIndex)
                                    }
                                }
                            }
                            return null
                        }

                        override fun visitEnd() {
                            if (metadataMode && (methodNullUnmarked || methodSuppressed)) return
                            if (!methodIsConstructor && !isPrimitiveOrVoid(methodReturnType.descriptor)) {
                                val resolved = if (metadataMode) returnValue ?: "nonNull" else returnValue
                                if (resolved != null) {
                                    record(
                                        facts,
                                        Fact(
                                            methodOwner,
                                            methodName,
                                            methodDescriptor,
                                            "method",
                                            "return",
                                            null,
                                            resolved,
                                        ),
                                    )
                                }
                            }
                            for (index in methodArgTypes.indices) {
                                if (isPrimitiveOrVoid(methodArgTypes[index].descriptor)) continue
                                if (metadataMode && index in paramNullUnmarked) continue
                                val resolved =
                                    if (metadataMode) paramValues[index] ?: "nonNull" else paramValues[index]
                                if (resolved != null) {
                                    record(
                                        facts,
                                        Fact(
                                            methodOwner,
                                            methodName,
                                            methodDescriptor,
                                            "method",
                                            "parameter",
                                            index,
                                            resolved,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            },
            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
    }

    private fun mergeValue(existing: String?, incoming: String): String {
        if (existing == null) return incoming
        if (existing == incoming) return existing
        return if (existing == "nullable" || incoming == "nullable") "nullable" else "nonNull"
    }

    private fun isPrimitiveOrVoid(descriptor: String): Boolean {
        val sort = Type.getType(descriptor).sort
        return sort != Type.OBJECT && sort != Type.ARRAY
    }

    private fun classify(descriptor: String): String? {
        val simpleName = descriptor
            .removePrefix("L")
            .removeSuffix(";")
            .substringAfterLast('/')
            .substringAfterLast('.')
            .lowercase()
        return when (simpleName) {
            "nullable", "checkfornull", "allownull" -> "nullable"
            "nonnull", "notnull" -> "nonNull"
            else -> null
        }
    }

    private fun isNullUnmarked(descriptor: String): Boolean {
        return simpleAnnotationName(descriptor) == "nullunmarked"
    }

    private fun isSuppressWarnings(descriptor: String): Boolean {
        return descriptor == "Ljava/lang/SuppressWarnings;"
    }

    private fun simpleAnnotationName(descriptor: String): String {
        return descriptor
            .removePrefix("L")
            .removeSuffix(";")
            .substringAfterLast('/')
            .substringAfterLast('.')
            .lowercase()
    }

    private class SuppressWarningsVisitor(
        private val onNullAway: () -> Unit,
    ) : AnnotationVisitor(Opcodes.ASM9) {
        override fun visit(name: String?, value: Any?) {
            if (value is String && value.contains("NullAway")) {
                onNullAway()
            }
        }

        override fun visitArray(name: String?): AnnotationVisitor = this
    }

    private fun record(facts: MutableMap<String, Fact>, fact: Fact) {
        val key = fact.key()
        val existing = facts[key]
        if (existing == null || (existing.value == "nonNull" && fact.value == "nullable")) {
            facts[key] = fact
        }
    }

    data class Fact(
        val owner: String,
        val name: String,
        val descriptor: String,
        val subjectKind: String,
        val elementKind: String,
        val parameterIndex: Int?,
        val value: String,
    ) {
        fun key(): String = "$owner#$name$descriptor#$subjectKind#$elementKind#${parameterIndex ?: ""}"
    }

    data class ConversionResult(
        val classCount: Int,
        val facts: List<Fact>,
    ) {
        fun toSnapshot(): NullabilitySnapshot {
            return NullabilitySnapshot(
                facts = facts.map { fact ->
                    val subject = when (fact.subjectKind) {
                        "field" -> Subject.JavaField(fact.owner, fact.name, fact.descriptor)
                        else -> Subject.JavaMethod(fact.owner, fact.name, fact.descriptor)
                    }
                    val element = when (fact.elementKind) {
                        "return" -> Element.Return
                        "field" -> Element.Field
                        "parameter" -> Element.Parameter(
                            fact.parameterIndex
                                ?: error("parameter fact for ${fact.owner}.${fact.name} has no index")
                        )
                        else -> error("unsupported element kind '${fact.elementKind}'")
                    }
                    val value = JavaNullability.entries.firstOrNull { it.wireValue == fact.value }
                        ?: error("unsupported nullability value '${fact.value}'")
                    NullabilityFact(subject = subject, element = element, value = value)
                }
            )
        }

        fun toJson(): JsonObject = NullabilitySnapshotJson.encode(toSnapshot())
    }

    private val FACT_ORDER = compareBy<Fact>(
        { it.owner },
        { it.name },
        { it.descriptor },
        { it.subjectKind },
        { it.elementKind },
        { it.parameterIndex ?: -1 },
    )
}
