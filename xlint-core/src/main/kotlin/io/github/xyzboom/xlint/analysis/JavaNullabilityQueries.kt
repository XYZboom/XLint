package io.github.xyzboom.xlint.analysis

import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiCompiledFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiParameter
import io.github.xyzboom.xlint.XLintContext
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaSuccessCallInfo
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtProperty

/**
 * Unified entry points for querying Java declaration nullability.
 *
 * Rules should use these helpers instead of resolving [Subject] and [Element]
 * manually, so that PSI elements, Kotlin Analysis API symbols and Kotlin
 * expressions all go through the same mapping and backend fallback rules.
 */

fun XLintContext.nullabilityOf(psiElement: PsiElement?): JavaNullability {
    return when (psiElement) {
        is PsiMethod -> psiElement.toJavaMethodSubject()
            ?.let { queryNullability(it, Element.Return, psiElement.nullabilityScope()) }
            ?: JavaNullability.UNKNOWN

        is PsiField -> psiElement.toJavaFieldSubject()
            ?.let { queryNullability(it, Element.Field, psiElement.nullabilityScope()) }
            ?: JavaNullability.UNKNOWN

        is PsiParameter -> {
            val method = psiElement.declarationScope as? PsiMethod
                ?: return JavaNullability.UNKNOWN
            val index = method.parameterList.parameters.indexOf(psiElement)
            if (index < 0) return JavaNullability.UNKNOWN
            method.toJavaMethodSubject()
                ?.let { queryNullability(it, Element.Parameter(index), method.nullabilityScope()) }
                ?: JavaNullability.UNKNOWN
        }

        else -> JavaNullability.UNKNOWN
    }
}

/**
 * Returns a direct Java field/getter fact for [symbol], or follows an immutable
 * platform-typed Kotlin property initializer when no direct fact exists.
 */
fun XLintContext.nullabilityOf(symbol: KaVariableSymbol): JavaNullability {
    return nullabilityOfVariable(symbol, HashSet())
}

private fun XLintContext.nullabilityOfVariable(
    symbol: KaVariableSymbol,
    visited: MutableSet<PsiElement>,
): JavaNullability {
    val direct = when (symbol) {
        is KaSyntheticJavaPropertySymbol -> symbol.toJavaGetterSubject()
            ?.let { queryNullability(it, Element.Return, symbol.javaGetterSymbol.nullabilityScope()) }
            ?: JavaNullability.UNKNOWN

        is KaJavaFieldSymbol -> symbol.toJavaFieldSubject()
            ?.let { queryNullability(it, Element.Field, symbol.nullabilityScope()) }
            ?: JavaNullability.UNKNOWN

        else -> JavaNullability.UNKNOWN
    }
    if (direct != JavaNullability.UNKNOWN) return direct
    if (symbol is KaSyntheticJavaPropertySymbol || symbol is KaJavaFieldSymbol) {
        val fromStub = nullabilityFromStubType(symbol)
        if (fromStub != JavaNullability.UNKNOWN) return fromStub
    }
    return session.nullabilityOfInitializer(this, symbol, visited)
}

fun XLintContext.nullabilityOf(symbol: KaCallableSymbol, element: Element): JavaNullability {
    val subject = symbol.toJavaMethodSubject() ?: return JavaNullability.UNKNOWN
    val fromBackend = queryNullability(subject, element, symbol.nullabilityScope())
    if (fromBackend != JavaNullability.UNKNOWN) return fromBackend
    val fromStub = nullabilityFromStubType(symbol, element)
    return if (fromStub != JavaNullability.UNKNOWN) fromStub else JavaNullability.UNKNOWN
}

private fun XLintContext.nullabilityFromStubType(symbol: KaVariableSymbol): JavaNullability {
    return with(session) {
        kaaTypeNullability(symbol.returnType)
    }
}

private fun XLintContext.nullabilityFromStubType(
    symbol: KaCallableSymbol,
    element: Element,
): JavaNullability {
    return with(session) {
        val type = when (element) {
            Element.Return -> symbol.returnType
            is Element.Parameter -> (symbol as? KaFunctionSymbol)
                ?.valueParameters
                ?.getOrNull(element.index)
                ?.returnType

            Element.Field -> null
        }
        type?.let { kaaTypeNullability(it) } ?: JavaNullability.UNKNOWN
    }
}

private fun KaSession.kaaTypeNullability(type: KaType): JavaNullability {
    return when {
        type is KaErrorType -> JavaNullability.UNKNOWN
        type.isMarkedNullable -> JavaNullability.NULLABLE
        !type.hasFlexibleNullability -> JavaNullability.NONNULL
        else -> JavaNullability.UNKNOWN
    }
}

/**
 * Resolves a Kotlin expression to its Java declaration and queries the
 * configured backend. Non-Java expressions return [JavaNullability.UNKNOWN].
 */
fun KaSession.nullabilityOf(context: XLintContext, expression: KtExpression): JavaNullability {
    return nullabilityOf(context, expression, HashSet())
}

private fun KaSession.nullabilityOf(
    context: XLintContext,
    expression: KtExpression,
    visited: MutableSet<PsiElement>,
): JavaNullability {
    val callInfo = expression.resolveToCall()
    if (callInfo !is KaSuccessCallInfo) return JavaNullability.UNKNOWN
    return when (val call = callInfo.call) {
        is KaFunctionCall<*> -> context.nullabilityOf(call.symbol, Element.Return)
        is KaVariableAccessCall -> context.nullabilityOfVariable(call.symbol, visited)
        else -> JavaNullability.UNKNOWN
    }
}

/**
 * Follows Kotlin property/local-variable initialization (for example
 * `val method = Class.forName(name).getMethod(...)`). This lets a definite Java
 * fact propagate through a Kotlin declaration without treating arbitrary
 * platform-typed values as known.
 */
private fun KaSession.nullabilityOfInitializer(
    context: XLintContext,
    symbol: KaVariableSymbol,
    visited: MutableSet<PsiElement>,
): JavaNullability {
    val property = symbol.psi as? KtProperty ?: return JavaNullability.UNKNOWN
    if (property.isVar) return JavaNullability.UNKNOWN
    val modifiers = property.modifierList
    if (modifiers?.hasModifier(KtTokens.OPEN_KEYWORD) == true ||
        modifiers?.hasModifier(KtTokens.OVERRIDE_KEYWORD) == true
    ) {
        return JavaNullability.UNKNOWN
    }
    if (!symbol.returnType.hasFlexibleNullability) return JavaNullability.UNKNOWN
    if (!visited.add(property)) return JavaNullability.UNKNOWN
    val initializer = property.initializer ?: return JavaNullability.UNKNOWN
    return nullabilityOf(context, initializer, visited)
}

private fun PsiElement.nullabilityScope(): JavaNullabilityScope {
    if (this is PsiCompiledElement || containingFile is PsiCompiledFile) {
        return JavaNullabilityScope.JAR
    }
    val file = containingFile
    if (file != null && file.virtualFile?.isInLocalFileSystem == false) {
        return JavaNullabilityScope.JAR
    }
    return JavaNullabilityScope.SOURCE
}

private fun KaCallableSymbol.nullabilityScope(): JavaNullabilityScope {
    return if (origin == KaSymbolOrigin.JAVA_LIBRARY) {
        JavaNullabilityScope.JAR
    } else {
        JavaNullabilityScope.SOURCE
    }
}
