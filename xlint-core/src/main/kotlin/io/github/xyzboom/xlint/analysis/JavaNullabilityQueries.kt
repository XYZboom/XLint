package io.github.xyzboom.xlint.analysis

import com.intellij.psi.PsiAnnotation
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
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtProperty

/**
 * Unified entry points for reading Java declaration nullability.
 *
 * Annotated stub classfiles are the single source of truth. Kotlin-side queries
 * read the type KAA resolved from those classfiles; Java PSI queries read the
 * Java declaration annotations directly. There is no backend lookup fallback.
 */

fun XLintContext.nullabilityOf(psiElement: PsiElement?): JavaNullability {
    return when (psiElement) {
        is PsiMethod -> {
            val annotations = psiElement.modifierList.annotations.toList() +
                psiElement.returnTypeElement?.annotations.orEmpty().toList()
            annotations.toNullability()
        }

        is PsiField -> {
            val annotations = psiElement.modifierList?.annotations.orEmpty().toList() +
                psiElement.typeElement?.annotations.orEmpty().toList()
            annotations.toNullability()
        }

        is PsiParameter -> {
            val annotations = psiElement.modifierList?.annotations.orEmpty().toList() +
                psiElement.typeElement?.annotations.orEmpty().toList()
            annotations.toNullability()
        }

        else -> JavaNullability.UNKNOWN
    }
}

private fun Iterable<PsiAnnotation>.toNullability(): JavaNullability {
    for (annotation in this) {
        val qualifiedName = annotation.qualifiedName ?: continue
        when {
            qualifiedName.endsWith(".Nullable") ||
                qualifiedName.endsWith("CheckForNull") ||
                qualifiedName.endsWith(".NullAllowed") -> return JavaNullability.NULLABLE

            qualifiedName.endsWith(".NonNull") ||
                qualifiedName.endsWith(".NotNull") ||
                qualifiedName.endsWith(".Nonnull") -> return JavaNullability.NONNULL
        }
    }
    return JavaNullability.UNKNOWN
}

/**
 * Returns stub-derived nullability for a Java field/getter, or follows an
 * immutable platform-typed Kotlin property initializer when no stub type is
 * available.
 */
fun XLintContext.nullabilityOf(symbol: KaVariableSymbol): JavaNullability {
    return nullabilityOfVariable(symbol, HashSet())
}

private fun XLintContext.nullabilityOfVariable(
    symbol: KaVariableSymbol,
    visited: MutableSet<PsiElement>,
): JavaNullability {
    if (symbol is KaSyntheticJavaPropertySymbol || symbol is KaJavaFieldSymbol) {
        val fromStub = nullabilityFromStubType(symbol)
        if (fromStub != JavaNullability.UNKNOWN) return fromStub
    }
    return session.nullabilityOfInitializer(this, symbol, visited)
}

fun XLintContext.nullabilityOf(symbol: KaCallableSymbol, element: Element): JavaNullability {
    if (!symbol.isJavaCallable()) return JavaNullability.UNKNOWN
    return nullabilityFromStubType(symbol, element)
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

/** A flexible Java type can hide missing classes in either bound or in a nested argument. */
fun KaSession.isUnresolved(type: KaType): Boolean = when (type) {
    is KaErrorType -> true
    is KaFlexibleType -> isUnresolved(type.lowerBound) || isUnresolved(type.upperBound)
    is KaClassType -> type.expandedSymbol == null || type.typeArguments.any { argument ->
        argument.type?.let { isUnresolved(it) } == true
    }
    else -> false
}

private fun KaSession.kaaTypeNullability(type: KaType): JavaNullability {
    return when {
        isUnresolved(type) -> JavaNullability.UNKNOWN
        type.isMarkedNullable -> JavaNullability.NULLABLE
        !type.hasFlexibleNullability -> JavaNullability.NONNULL
        else -> JavaNullability.UNKNOWN
    }
}

/**
 * Resolves a Kotlin expression to its Java declaration and reads the
 * stub-derived KAA type. Non-Java expressions return [JavaNullability.UNKNOWN].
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
 * `val method = Class.forName(name).getMethod(...)`).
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
    if (!symbol.returnType.hasFlexibleNullability || isUnresolved(symbol.returnType)) return JavaNullability.UNKNOWN
    if (!visited.add(property)) return JavaNullability.UNKNOWN
    val initializer = property.initializer ?: return JavaNullability.UNKNOWN
    return nullabilityOf(context, initializer, visited)
}
