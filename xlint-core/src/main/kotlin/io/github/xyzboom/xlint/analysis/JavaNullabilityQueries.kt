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
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.psi.KtExpression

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

fun XLintContext.nullabilityOf(symbol: KaVariableSymbol): JavaNullability {
    return when (symbol) {
        is KaSyntheticJavaPropertySymbol -> symbol.toJavaGetterSubject()
            ?.let { queryNullability(it, Element.Return, symbol.javaGetterSymbol.nullabilityScope()) }
            ?: JavaNullability.UNKNOWN

        is KaJavaFieldSymbol -> symbol.toJavaFieldSubject()
            ?.let { queryNullability(it, Element.Field, symbol.nullabilityScope()) }
            ?: JavaNullability.UNKNOWN

        else -> JavaNullability.UNKNOWN
    }
}

fun XLintContext.nullabilityOf(symbol: KaCallableSymbol, element: Element): JavaNullability {
    return symbol.toJavaMethodSubject()
        ?.let { queryNullability(it, element, symbol.nullabilityScope()) }
        ?: JavaNullability.UNKNOWN
}

/**
 * Resolves a Kotlin expression to its Java declaration and queries the
 * configured backend. Non-Java expressions return [JavaNullability.UNKNOWN].
 */
fun KaSession.nullabilityOf(context: XLintContext, expression: KtExpression): JavaNullability {
    val callInfo = expression.resolveToCall()
    if (callInfo !is KaSuccessCallInfo) return JavaNullability.UNKNOWN
    return when (val call = callInfo.call) {
        is KaFunctionCall<*> -> context.nullabilityOf(call.symbol, Element.Return)
        is KaVariableAccessCall -> context.nullabilityOf(call.symbol)
        else -> JavaNullability.UNKNOWN
    }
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
