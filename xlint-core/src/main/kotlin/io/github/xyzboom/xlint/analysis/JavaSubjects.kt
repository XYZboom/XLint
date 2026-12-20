package io.github.xyzboom.xlint.analysis

import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.PsiWildcardType
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol

/**
 * Builds the protocol subject for a Java callable symbol.
 *
 * Returns null for non-Java symbols and for symbols without a Java PSI method
 * (those are simply unknown to the protocol).
 */
fun KaCallableSymbol.toJavaMethodSubject(): Subject.JavaMethod? {
    if (origin != KaSymbolOrigin.JAVA_SOURCE && origin != KaSymbolOrigin.JAVA_LIBRARY) {
        return null
    }
    val method = psi as? PsiMethod ?: return null
    return method.toJavaMethodSubject()
}

fun PsiMethod.toJavaMethodSubject(): Subject.JavaMethod? {
    val owner = containingClass?.jvmInternalName() ?: return null
    val methodName = if (isConstructor) "<init>" else name
    val descriptor = buildString {
        append('(')
        parameterList.parameters.forEach { append(it.type.jvmDescriptor()) }
        append(')')
        append(returnType?.jvmDescriptor() ?: "V")
    }
    return Subject.JavaMethod(owner = owner, name = methodName, descriptor = descriptor)
}

fun KaJavaFieldSymbol.toJavaFieldSubject(): Subject.JavaField? {
    if (origin != KaSymbolOrigin.JAVA_SOURCE && origin != KaSymbolOrigin.JAVA_LIBRARY) {
        return null
    }
    val field = psi as? PsiField ?: return null
    return field.toJavaFieldSubject()
}

fun PsiField.toJavaFieldSubject(): Subject.JavaField? {
    val owner = containingClass?.jvmInternalName() ?: return null
    return Subject.JavaField(owner = owner, name = name, descriptor = type.jvmDescriptor())
}

/**
 * A synthetic Java property is exposed through its Java getter. Its result
 * nullability is the nullability of the corresponding Java method return.
 */
fun KaSyntheticJavaPropertySymbol.toJavaGetterSubject(): Subject.JavaMethod? {
    return javaGetterSymbol.toJavaMethodSubject()
}

private fun PsiClass.jvmInternalName(): String? {
    val nested = ArrayList<String>()
    var current: PsiClass? = this
    while (current?.containingClass != null) {
        nested.add(current.name ?: return null)
        current = current.containingClass
    }
    val top = current ?: return null
    val base = top.qualifiedName?.replace('.', '/') ?: return null
    if (nested.isEmpty()) return base
    return base + "$" + nested.asReversed().joinToString("$")
}

private fun PsiType.jvmDescriptor(depth: Int = 0): String = when (this) {
    is PsiPrimitiveType -> when (name) {
        "void" -> "V"
        "boolean" -> "Z"
        "byte" -> "B"
        "char" -> "C"
        "short" -> "S"
        "int" -> "I"
        "long" -> "J"
        "float" -> "F"
        "double" -> "D"
        else -> "Ljava/lang/Object;"
    }

    is PsiArrayType -> "[" + componentType.jvmDescriptor(depth)

    is PsiClassType -> {
        val resolved = resolve()
        if (resolved is PsiTypeParameter && depth < 8) {
            resolved.extendsList.referencedTypes.firstOrNull()
                ?.jvmDescriptor(depth + 1)
                ?: "Ljava/lang/Object;"
        } else {
            val internalName = resolved?.jvmInternalName()
            if (internalName != null) {
                "L$internalName;"
            } else {
                val raw = rawType().canonicalText
                // Unresolved single-letter type variables (e.g. generic method's
                // `T`) erase to Object; unresolved ordinary class names keep their
                // original descriptor form.
                if (raw.length == 1 && raw[0].isUpperCase()) {
                    "Ljava/lang/Object;"
                } else {
                    "L${raw.replace('.', '/')};"
                }
            }
        }
    }

    is PsiWildcardType -> "Ljava/lang/Object;"
    else -> "Ljava/lang/Object;"
}
