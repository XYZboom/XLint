package com.github.tnoalex.runner

import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.TypePath
import org.objectweb.asm.TypeReference

/** One explicit nullability annotation already present in an original classfile. */
internal data class NullabilityAnnotation(
    val descriptor: String,
    val value: String,
)

/** Classifies JSpecify/Android/JetBrains/JSR-305-style nullability annotation names. */
internal fun classifyNullabilityAnnotation(annotation: String): String? {
    val simple = annotation
        .removePrefix("@")
        .removePrefix("L")
        .removeSuffix(";")
        .substringAfterLast('.')
        .substringAfterLast('/')
        .lowercase()
    return when (simple) {
        "nullable", "checkfornull", "allownull", "recentlynullable" -> "nullable"
        "nonnull", "notnull", "recentlynonnull" -> "nonNull"
        else -> null
    }
}

/**
 * Explicit element-level nullability annotations found in an original classfile.
 *
 * Both declaration annotations and top-level type-use annotations are indexed.
 * Nested type-use annotations (for example annotations on type arguments) are
 * intentionally ignored because XLint facts currently only model the top-level
 * element.
 */
internal class ClassFileNullability private constructor(
    private val fields: Map<String, List<NullabilityAnnotation>>,
    private val methodReturns: Map<String, List<NullabilityAnnotation>>,
    private val methodParameters: Map<String, Map<Int, List<NullabilityAnnotation>>>,
) {
    fun field(name: String, descriptor: String): List<NullabilityAnnotation> =
        fields[key(name, descriptor)].orEmpty()

    fun methodReturn(name: String, descriptor: String): List<NullabilityAnnotation> =
        methodReturns[key(name, descriptor)].orEmpty()

    fun methodParameter(name: String, descriptor: String, index: Int): List<NullabilityAnnotation> =
        methodParameters[key(name, descriptor)]?.get(index).orEmpty()

    private fun key(name: String, descriptor: String): String = "$name$descriptor"

    companion object {
        fun read(bytes: ByteArray): ClassFileNullability {
            val fields = LinkedHashMap<String, MutableList<NullabilityAnnotation>>()
            val returns = LinkedHashMap<String, MutableList<NullabilityAnnotation>>()
            val parameters =
                LinkedHashMap<String, MutableMap<Int, MutableList<NullabilityAnnotation>>>()
            ClassReader(bytes).accept(
                object : ClassVisitor(Opcodes.ASM9) {
                    override fun visitField(
                        access: Int,
                        name: String,
                        descriptor: String,
                        signature: String?,
                        value: Any?,
                    ): FieldVisitor? {
                        val key = "$name$descriptor"
                        return object : FieldVisitor(Opcodes.ASM9) {
                            override fun visitAnnotation(
                                descriptor: String,
                                visible: Boolean,
                            ): AnnotationVisitor? {
                                record(fields, key, descriptor)
                                return null
                            }

                            override fun visitTypeAnnotation(
                                typeRef: Int,
                                typePath: TypePath?,
                                descriptor: String,
                                visible: Boolean,
                            ): AnnotationVisitor? {
                                if (typePath == null &&
                                    TypeReference(typeRef).sort == TypeReference.FIELD
                                ) {
                                    record(fields, key, descriptor)
                                }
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
                    ): MethodVisitor? {
                        val key = "$name$descriptor"
                        return object : MethodVisitor(Opcodes.ASM9) {
                            override fun visitAnnotation(
                                descriptor: String,
                                visible: Boolean,
                            ): AnnotationVisitor? {
                                record(returns, key, descriptor)
                                return null
                            }

                            override fun visitTypeAnnotation(
                                typeRef: Int,
                                typePath: TypePath?,
                                descriptor: String,
                                visible: Boolean,
                            ): AnnotationVisitor? {
                                if (typePath == null) {
                                    when (TypeReference(typeRef).sort) {
                                        TypeReference.METHOD_RETURN ->
                                            record(returns, key, descriptor)
                                        TypeReference.METHOD_FORMAL_PARAMETER -> {
                                            val index =
                                                TypeReference(typeRef).formalParameterIndex
                                            record(parameters, key, index, descriptor)
                                        }
                                    }
                                }
                                return null
                            }

                            override fun visitParameterAnnotation(
                                parameter: Int,
                                descriptor: String,
                                visible: Boolean,
                            ): AnnotationVisitor? {
                                record(parameters, key, parameter, descriptor)
                                return null
                            }
                        }
                    }
                },
                ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
            )
            return ClassFileNullability(fields, returns, parameters)
        }

        private fun record(
            target: MutableMap<String, MutableList<NullabilityAnnotation>>,
            key: String,
            descriptor: String,
        ) {
            val value = classifyNullabilityAnnotation(descriptor) ?: return
            val annotations = target.getOrPut(key) { ArrayList() }
            if (annotations.none { it.descriptor == descriptor && it.value == value }) {
                annotations.add(NullabilityAnnotation(descriptor, value))
            }
        }

        private fun record(
            target: MutableMap<String, MutableMap<Int, MutableList<NullabilityAnnotation>>>,
            key: String,
            parameterIndex: Int,
            descriptor: String,
        ) {
            val value = classifyNullabilityAnnotation(descriptor) ?: return
            val annotations = target.getOrPut(key) { LinkedHashMap() }
                .getOrPut(parameterIndex) { ArrayList() }
            if (annotations.none { it.descriptor == descriptor && it.value == value }) {
                annotations.add(NullabilityAnnotation(descriptor, value))
            }
        }
    }
}
