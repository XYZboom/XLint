package com.github.tnoalex.processor.kotlin.withJava

import com.github.tnoalex.processor.utils.startPosition
import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.kotlin.withJava.PlatformArgumentPassedToNonNullKotlinParamIssue
import com.github.tnoalex.processor.utils.filePath
import com.intellij.lang.Language
import com.intellij.lang.java.JavaLanguage
import com.intellij.psi.*
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.issueAnchorOf
import io.github.xyzboom.xlint.analysis.nullabilityOf
import io.github.xyzboom.xlint.annotations.Processor
import io.github.xyzboom.xlint.processor.IJavaProcessor
import io.github.xyzboom.xlint.visitor.JavaXLintRecursiveElementVisitor
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.javaInterop.KaElementJavaView
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.psi.KtParameter

@Processor
class PlatformArgumentToNonNullKotlinParameterProcessor : IJavaProcessor {
    override val severity: Severity = Severity.CODE_SMELL
    override val supportLanguage: List<Language>
        get() = listOf(JavaLanguage.INSTANCE, KotlinLanguage.INSTANCE)

    context(context: XLintContext)
    override fun process(file: PsiJavaFile) {
        if (context.confidenceLevel > PlatformArgumentPassedToNonNullKotlinParamIssue.normal) return
        file.accept(Visitor(context))
    }

    private class Visitor(context: XLintContext) : JavaXLintRecursiveElementVisitor(context) {
        @OptIn(KaExperimentalApi::class)
        override fun visitMethodCallExpression(expression: PsiMethodCallExpression) {
            val target = expression.methodExpression.resolve() as? KaElementJavaView
            val kotlinFunction = target?.kotlinOrigin as? org.jetbrains.kotlin.psi.KtNamedFunction ?: return
            val args = expression.argumentList.expressions
            val params = kotlinFunction.valueParameters
            for (index in args.indices) {
                val paramIndex = if (index < params.size) index else params.lastIndex
                if (paramIndex < 0) continue
                val kotlinParam = params[paramIndex]
                val typeText = kotlinParam.typeReference?.text ?: continue
                if (typeText.endsWith("?")) continue
                val argument = args[index]
                if (argument is PsiLiteralExpression || argument is PsiNewExpression || argument is PsiArrayInitializerExpression) continue
                val type = argument.type ?: continue
                if (type is PsiPrimitiveType || type is PsiArrayType) continue
                val resolvedValue: PsiElement? = when (argument) {
                    is PsiReferenceExpression -> argument.resolve()
                    is PsiMethodCallExpression -> argument.methodExpression.resolve()
                    else -> null
                }
                val inferred = context.nullabilityOf(resolvedValue)
                if (inferred == JavaNullability.NONNULL) continue
                val resolvedOwner = resolvedValue as? PsiModifierListOwner
                if (inferred == JavaNullability.UNKNOWN && resolvedOwner?.modifierList?.annotations?.any { annotation ->
                        val name = annotation.qualifiedName.orEmpty()
                        name.contains("NotNull", true) || name.contains("NonNull", true) ||
                            name.contains("Nullable", true) || name.contains("CheckForNull", true)
                    } == true) continue
                context.reportIssue(
                    PlatformArgumentPassedToNonNullKotlinParamIssue(
                        expression.filePath,
                        argument.text,
                        argument.startPosition,
                        kotlinFunction.name ?: continue,
                        paramIndex,
                        anchor = issueAnchorOf(kotlinFunction)
                    )
                )
            }
            super.visitMethodCallExpression(expression)
        }
    }
}
