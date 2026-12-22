package io.github.xyzboom.xlint.analysis

import com.github.tnoalex.issues.IssueAnchor
import com.github.tnoalex.issues.IssueAnchorKind
import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.PsiTypes
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * Builds the coarse declaration-level anchor for a Java or Kotlin symbol/PSI
 * element. The anchor intentionally excludes parameter indexes and whether an
 * issue concerns a parameter or a return value.
 */
fun issueAnchorOf(psi: PsiElement?): IssueAnchor? = when (psi) {
    is PsiMethod -> issueAnchorOf(psi)
    is PsiField -> issueAnchorOf(psi)
    is PsiClass -> IssueAnchor(
        language = "java",
        owner = psi.qualifiedName ?: psi.name ?: "<anonymous>",
        kind = IssueAnchorKind.TYPE,
        name = psi.name ?: "<anonymous>",
    )
    is KtNamedFunction -> issueAnchorOf(psi)
    is KtProperty -> issueAnchorOf(psi)
    is KtParameter -> psi.getStrictParentOfType<KtNamedFunction>()?.let { issueAnchorOf(it) }
    is KtClassOrObject -> IssueAnchor(
        language = "kotlin",
        owner = psi.fqName?.asString() ?: "<anonymous>",
        kind = IssueAnchorKind.TYPE,
        name = psi.name ?: "<anonymous>",
    )
    else -> null
}

fun issueAnchorOf(method: PsiMethod): IssueAnchor {
    val owner = method.containingClass?.qualifiedName ?: "<unknown>"
    val isConstructor = method.isConstructor
    val name = if (isConstructor) method.containingClass?.name ?: method.name else method.name
    val parameters = method.parameterList.parameters.joinToString(separator = "") { parameter ->
        parameter.type.toJvmDescriptor()
    }
    val returnDescriptor = if (isConstructor) {
        "V"
    } else {
        (method.returnType ?: PsiTypes.voidType()).toJvmDescriptor()
    }
    return IssueAnchor(
        language = "java",
        owner = owner,
        kind = if (isConstructor) IssueAnchorKind.CONSTRUCTOR else IssueAnchorKind.METHOD,
        name = name,
        descriptor = "($parameters)$returnDescriptor",
    )
}

fun issueAnchorOf(field: PsiField): IssueAnchor {
    return IssueAnchor(
        language = "java",
        owner = field.containingClass?.qualifiedName ?: "<unknown>",
        kind = IssueAnchorKind.FIELD,
        name = field.name,
        descriptor = field.type.toJvmDescriptor(),
    )
}

fun issueAnchorOf(function: KtNamedFunction): IssueAnchor {
    val owner = function.containingClassOrObject?.fqName?.asString()
        ?: function.containingKtFile.packageFqName.asString().ifEmpty { "<root>" }
    val parameterTypes = function.valueParameters.joinToString(prefix = "(", postfix = ")") {
        it.typeReference?.text ?: "?"
    }
    val returnType = function.typeReference?.text ?: "Unit"
    return IssueAnchor(
        language = "kotlin",
        owner = owner,
        kind = IssueAnchorKind.METHOD,
        name = function.name ?: "<anonymous>",
        descriptor = "$parameterTypes:$returnType",
    )
}

fun issueAnchorOf(property: KtProperty): IssueAnchor {
    val owner = property.containingClassOrObject?.fqName?.asString()
        ?: property.getStrictParentOfType<KtNamedFunction>()?.fqName?.asString()
        ?: property.containingKtFile.packageFqName.asString().ifEmpty { "<root>" }
    return IssueAnchor(
        language = "kotlin",
        owner = owner,
        kind = IssueAnchorKind.PROPERTY,
        name = property.name ?: "<anonymous>",
        descriptor = property.typeReference?.text,
    )
}

/**
 * Maps synthetic Java property views to their backing Java getter so field-like
 * Kotlin access and explicit getter calls share one anchor. A direct Java field
 * access stays anchored to the field declaration.
 */
fun issueAnchorOf(symbol: KaCallableSymbol?): IssueAnchor? {
    if (symbol == null) return null
    if (symbol is KaSyntheticJavaPropertySymbol) {
        symbol.javaGetterSymbol.let { getter ->
            issueAnchorOf(getter as KaCallableSymbol)?.let { return it }
        }
        (symbol.psi as? PsiField)?.let { return issueAnchorOf(it) }
    }
    if (symbol is KaJavaFieldSymbol) {
        ((symbol.psi as? PsiField) ?: (symbol.realPsi as? PsiField))?.let { return issueAnchorOf(it) }
    }
    val psi = symbol.psi ?: symbol.realPsi
    issueAnchorOf(psi)?.let { return it }
    return fallbackAnchor(symbol)
}

fun issueAnchorOf(symbol: KaVariableSymbol?): IssueAnchor? = issueAnchorOf(symbol as KaCallableSymbol?)

private fun fallbackAnchor(symbol: KaCallableSymbol): IssueAnchor {
    val callableId = symbol.callableId
    val owner = callableId?.classId?.asFqNameString()
        ?: callableId?.packageName?.asString()?.ifEmpty { "<root>" }
        ?: "<unknown>"
    val name = callableId?.callableName?.asString() ?: "<anonymous>"
    val kind = when {
        symbol is KaSyntheticJavaPropertySymbol || symbol is KaPropertySymbol -> IssueAnchorKind.PROPERTY
        symbol is KaJavaFieldSymbol || symbol is KaVariableSymbol -> IssueAnchorKind.FIELD
        name == "<init>" -> IssueAnchorKind.CONSTRUCTOR
        symbol is KaFunctionSymbol || symbol is KaNamedFunctionSymbol -> IssueAnchorKind.METHOD
        else -> IssueAnchorKind.UNKNOWN
    }
    val language = when (symbol) {
        is KaJavaFieldSymbol, is KaSyntheticJavaPropertySymbol -> "java"
        else -> "kotlin"
    }
    return IssueAnchor(language = language, owner = owner, kind = kind, name = name)
}

private fun PsiType.toJvmDescriptor(): String {
    if (this is PsiPrimitiveType) {
        return when (this.name) {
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
    }
    if (this is PsiArrayType) {
        return "[" + componentType.toJvmDescriptor()
    }
    if (this is PsiClassType) {
        val resolved = resolve()
        val internalName = when (resolved) {
            is PsiTypeParameter -> "java/lang/Object"
            is PsiClass -> resolved.jvmInternalName()
            else -> "java/lang/Object"
        }
        return "L$internalName;"
    }
    return "Ljava/lang/Object;"
}

private fun PsiClass.jvmInternalName(): String {
    val enclosing = containingClass
    if (enclosing != null) {
        return enclosing.jvmInternalName() + "$" + name
    }
    val qn = qualifiedName ?: name ?: "<anonymous>"
    return qn.replace('.', '/')
}
