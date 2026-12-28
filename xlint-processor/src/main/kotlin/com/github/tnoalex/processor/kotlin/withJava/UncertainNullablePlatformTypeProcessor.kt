package com.github.tnoalex.processor.kotlin.withJava

import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.IssueAnchor
import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.kotlin.withJava.NullablePassedToPlatformParamIssue
import com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformCallerIssue
import com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformExpressionUsageIssue
import com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformTypeInPropertyIssue
import com.github.tnoalex.issues.kotlin.withJava.nonnullAssertion.NonNullAssertionOnNullableTypeIssue
import com.github.tnoalex.issues.kotlin.withJava.nonnullAssertion.NonNullAssertionOnPlatformTypeIssue
import com.github.tnoalex.processor.utils.filePath
import com.github.tnoalex.processor.utils.referenceExpressionSelfOrInChildren
import com.github.tnoalex.processor.utils.startPosition
import com.intellij.lang.Language
import com.intellij.lang.java.JavaLanguage
import com.intellij.psi.PsiClass
import com.intellij.psi.impl.source.tree.LeafPsiElement
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.issueAnchorOf
import io.github.xyzboom.xlint.analysis.nullabilityOf
import io.github.xyzboom.xlint.annotations.Processor
import io.github.xyzboom.xlint.processor.IKotlinProcessor
import io.github.xyzboom.xlint.visitor.KtXLintTreeVisitorVoid
import io.github.xyzboom.xlint.visitor.analyze
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaSuccessCallInfo
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.isLocal
import org.jetbrains.kotlin.analysis.api.symbols.isTopLevel
import org.jetbrains.kotlin.analysis.api.symbols.name
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.*
import org.jetbrains.kotlin.types.Variance
import org.slf4j.LoggerFactory

@Processor
class UncertainNullablePlatformTypeProcessor : IKotlinProcessor {
    override val severity: Severity = Severity.CODE_SMELL
    override val supportLanguage: List<Language>
        get() = listOf(JavaLanguage.INSTANCE, KotlinLanguage.INSTANCE)

    context(context: XLintContext)
    override fun process(file: KtFile) {
        file.accept(KotlinPropertyVisitor(context))
    }

    @OptIn(KaExperimentalApi::class)
    private class KotlinPropertyVisitor(context: XLintContext) : KtXLintTreeVisitorVoid(context) {
        override fun visitCallExpression(expression: KtCallExpression) {
            if (context.confidenceLevel <= NullablePassedToPlatformParamIssue.normal) {
                checkParameter(expression)
            }
            super.visitCallExpression(expression)
        }

        override fun visitPostfixExpression(expression: KtPostfixExpression) {
            if (context.confidenceLevel <= NonNullAssertionOnPlatformTypeIssue.normal
                || context.confidenceLevel <= NonNullAssertionOnNullableTypeIssue.normal
            ) {
                checkNonNullAssertion(expression)
            }
            super.visitPostfixExpression(expression)
        }

        private fun checkNonNullAssertion(expression: KtPostfixExpression) {
            if (expression.operationToken != KtTokens.EXCLEXCL) return
            analyze {
                // in a.b!! a.b is the base expression
                val base = expression.baseExpression ?: return@analyze
                val type = base.expressionType ?: return@analyze
                if (context.skipUnresolved(expression, type)) return@analyze
                val inferred = nullabilityOf(context, base)
                val anchor = anchorOfExpression(base)
                if (inferred == JavaNullability.NONNULL) return@analyze
                if (inferred == JavaNullability.NULLABLE) {
                    if (context.confidenceLevel <= NonNullAssertionOnNullableTypeIssue.normal) {
                        context.reportIssue(
                            NonNullAssertionOnNullableTypeIssue(
                                expression.filePath,
                                expression.text.orEmpty(),
                                expression.startPosition,
                                anchor = anchor
                            )
                        )
                    }
                    return@analyze
                }
                if (type.hasFlexibleNullability || type.isNullable) {
                    if (context.confidenceLevel <= NonNullAssertionOnPlatformTypeIssue.normal && type.isFlexibleRecursive()) {
                        context.reportIssue(
                            NonNullAssertionOnPlatformTypeIssue(
                                expression.filePath,
                                expression.text.orEmpty(),
                                expression.startPosition,
                                anchor = anchor
                            )
                        )
                    } else if (context.confidenceLevel <= NonNullAssertionOnNullableTypeIssue.normal
                        && type.isNullable
                    ) {
                        context.reportIssue(
                            NonNullAssertionOnNullableTypeIssue(
                                expression.filePath,
                                expression.text.orEmpty(),
                                expression.startPosition,
                                anchor = anchor
                            )
                        )
                    }
                }
            }
        }

        override fun visitBinaryWithTypeRHSExpression(expression: KtBinaryExpressionWithTypeRHS) {
            if (context.confidenceLevel <= UncertainNullablePlatformExpressionUsageIssue.cast) {
                checkCast(expression)
            }
            super.visitBinaryWithTypeRHSExpression(expression)
        }

        private fun checkCast(expression: KtBinaryExpressionWithTypeRHS) {
            val elementType = expression.operationReference.getReferencedNameElementType()
            if (elementType != KtTokens.AS_KEYWORD) return
            analyze {
                val expectedType = expression.expectedType ?: return@analyze
                val leftExpr = expression.left
                val leftType = leftExpr.expressionType ?: return@analyze
                val inferred = nullabilityOf(context, leftExpr)
                if (inferred == JavaNullability.NONNULL || inferred == JavaNullability.NULLABLE) {
                    return@analyze
                }
                if (!leftType.isMarkedNullable && expectedType.isNullable) {
                    val target = expression.right?.type ?: return@analyze
                    if (context.skipUnresolved(expression, leftType, target, expectedType)) return@analyze
                    context.reportIssue(
                        UncertainNullablePlatformExpressionUsageIssue(
                            expression.filePath,
                            expression.text ?: "",
                            expression.startPosition,
                            expectedType.toString(),
                            leftType.toString(),
                            expectedType.render(position = Variance.INVARIANT),
                            ConfidenceLevel.LOW,
                            anchor = anchorOfExpression(leftExpr)
                        )
                    )
                }
            }
        }

        override fun visitExpression(expression: KtExpression) {
            if (context.confidenceLevel <= UncertainNullablePlatformExpressionUsageIssue.normal) {
                checkExpected(expression)
            }
            if (context.confidenceLevel <= UncertainNullablePlatformCallerIssue.normal) {
                checkCaller(expression)
            }
            super.visitExpression(expression)
        }

        private fun checkParameter(expression: KtCallExpression) {
            expression.calleeExpression ?: return
            analyze {
                val calleeTarget = expression.resolveSymbol() ?: return@analyze
                val args = expression.valueArguments
                val valueParameters = calleeTarget.valueParameters
                if (valueParameters.size != args.size) return@analyze
                for ((index, pair) in args.zip(valueParameters).withIndex()) {
                    val (actualArg, needArg) = pair
                    val argumentExpression = actualArg.getArgumentExpression() ?: continue
                    val actualType = argumentExpression.expressionType ?: continue
                    if (!actualType.isMarkedNullable) continue
                    val isNotPlatformType = needArg.annotations.classIds.any {
                        val qn = it.asFqNameString()
                        qn.contains("NotNull") || qn.contains("Nullable")
                    }
                    if (isNotPlatformType) continue
                    val needType = needArg.returnType
                    if (needType.hasFlexibleNullability) {
                        val inferred = context.nullabilityOf(calleeTarget, Element.Parameter(index))
                        if (inferred == JavaNullability.NULLABLE) continue
                        if (context.skipUnresolved(argumentExpression, actualType, needType)) continue
                        val targetPsi = calleeTarget.psi
                        val targetLine = targetPsi?.startPosition?.first ?: -1
                        context.reportIssue(
                            NullablePassedToPlatformParamIssue(
                                expression.filePath,
                                expression.text!!,
                                argumentExpression.startPosition,
                                targetPsi?.containingFile?.filePath ?: "unknown file",
                                calleeTarget.name?.toString() ?: "unknown method",
                                targetLine,
                                index,
                                anchor = issueAnchorOf(calleeTarget) ?: issueAnchorOf(targetPsi)
                            )
                        )
                    }
                }
            }
        }

        private fun checkCaller(expression: KtExpression) {
            val prevSibling = expression.prevSibling
            if (prevSibling !is LeafPsiElement) return
            if (prevSibling.elementType != KtTokens.DOT) return
            val callerExpr = prevSibling.prevSibling ?: return
            if (callerExpr !is KtExpression) return
            var unwrappedCaller: KtExpression = callerExpr
            while (unwrappedCaller is KtParenthesizedExpression) {
                unwrappedCaller = unwrappedCaller.expression ?: return
            }
            // A non-null assertion asserts the receiver is non-null; calling a member on it is safe.
            if (unwrappedCaller is KtPostfixExpression && unwrappedCaller.operationToken == KtTokens.EXCLEXCL) return
            analyze {
                val callerType = callerExpr.expressionType ?: return@analyze
                if (context.skipUnresolved(callerExpr, callerType)) return@analyze
                val inferred = nullabilityOf(context, callerExpr)
                if (inferred == JavaNullability.NONNULL) return@analyze
                if (inferred == JavaNullability.NULLABLE || (callerType.isNullable && callerType.isFlexibleRecursive())) {
                    context.reportIssue(
                        UncertainNullablePlatformCallerIssue(
                            callerExpr.filePath,
                            callerExpr.text!!,
                            callerExpr.startPosition,
                            callerExpr.smartCastInfo?.smartCastType?.render(position = Variance.INVARIANT)
                                ?: "no smart cast",
                            callerExpr.text!!,
                            anchor = anchorOfExpression(callerExpr)
                        )
                    )
                }
            }
        }

        private fun checkExpected(expression: KtExpression) {
            if (expression.parent is KtQualifiedExpression &&
                (expression.parent as KtQualifiedExpression).selectorExpression == expression
            ) return
            analyze {
                val expectedType = expression.expectedType ?: return@analyze
                if (expectedType.isNullable || expectedType.isFlexibleRecursive()) {
                    return@analyze
                }
                val type = expression.expressionType ?: return@analyze
                if ((type.hasFlexibleNullability || type.isNullable) && type.isFlexibleRecursive()) {
                    val callInfo = expression.resolveToCall()
                    if (callInfo !is KaSuccessCallInfo) return@analyze
                    if (context.skipUnresolved(expression, type, expectedType)) return@analyze
                    when (val call = callInfo.call) {
                        is KaFunctionCall<*> -> {
                            val inferred = context.nullabilityOf(call.symbol, Element.Return)
                            if (inferred != JavaNullability.NONNULL) {
                                reportPlatformExpressionUsage(
                                    expression,
                                    expectedType,
                                    type,
                                    issueAnchorOf(call.symbol),
                                    "return"
                                )
                            }
                        }

                        is KaVariableAccessCall -> {
                            val inferred = context.nullabilityOf(call.symbol)
                            val anchor = issueAnchorOf(call.symbol)
                            if (inferred != JavaNullability.NONNULL && !isElvisLeftOperand(expression)) {
                                if (call.symbol is KaSyntheticJavaPropertySymbol || call.symbol is KaJavaFieldSymbol) {
                                    reportPlatformExpressionUsage(
                                        expression,
                                        expectedType,
                                        type,
                                        anchor,
                                        "return"
                                    )
                                }
                            }
                            tryReportProperty(call.symbol, anchor)
                        }

                        else -> {}
                    }
                }
            }
        }


        private fun isElvisLeftOperand(expression: KtExpression): Boolean {
            var operand = expression
            val access = operand.parent as? KtDotQualifiedExpression
            if (access?.selectorExpression == operand) operand = access
            while (operand.parent is KtParenthesizedExpression) {
                operand = operand.parent as KtParenthesizedExpression
            }
            val parent = operand.parent as? KtBinaryExpression ?: return false
            return parent.operationToken == KtTokens.ELVIS && parent.left == operand
        }

        private fun KaSession.anchorOfExpression(expression: KtExpression, depth: Int = 0): IssueAnchor? {
            if (depth > 4) return null
            when (expression) {
                is KtParenthesizedExpression -> expression.expression?.let {
                    return anchorOfExpression(it, depth + 1)
                }
                is KtBinaryExpression -> if (expression.operationToken == KtTokens.ELVIS) {
                    expression.left?.let { anchorOfExpression(it, depth + 1) }?.let { return it }
                    expression.right?.let { anchorOfExpression(it, depth + 1) }?.let { return it }
                }
            }
            val target = when (expression) {
                is KtQualifiedExpression -> expression.selectorExpression ?: expression
                else -> expression
            }
            val callInfo = target.resolveToCall()
            if (callInfo is KaSuccessCallInfo) {
                when (val call = callInfo.call) {
                    is KaFunctionCall<*> -> issueAnchorOf(call.symbol)?.let { return it }
                    is KaVariableAccessCall -> {
                        val symbol = call.symbol
                        val psi = symbol.psi ?: symbol.realPsi
                        if (psi is KtProperty && psi.isLocal) {
                            psi.initializer?.let { anchorOfExpression(it, depth + 1) }?.let { return it }
                        }
                        issueAnchorOf(symbol)?.let { return it }
                    }
                    else -> {}
                }
            }
            for (reference in target.referenceExpressionSelfOrInChildren()) {
                val symbol = reference.resolveSymbol() as? KaCallableSymbol ?: continue
                issueAnchorOf(symbol)?.let { return it }
            }
            return anchorOfUnresolvedJavaMember(expression)
        }

        /**
         * Fallback for qualified Java member accesses whose K2 call resolution
         * is unavailable: resolve the selector against the receiver's Java PSI
         * class so the declaration anchor is still available.
         */
        private fun KaSession.anchorOfUnresolvedJavaMember(expression: KtExpression): IssueAnchor? {
            val qualified = expression as? KtQualifiedExpression ?: return null
            val selector = qualified.selectorExpression as? KtNameReferenceExpression ?: return null
            val receiverReference = qualified.receiverExpression
                .referenceExpressionSelfOrInChildren()
                .firstOrNull() ?: return null
            val receiverSymbol = receiverReference.resolveSymbol()
            val javaClass = receiverSymbol?.psi as? PsiClass ?: return null
            val name = selector.getReferencedName()
            val methods = javaClass.findMethodsByName(name, true).filter { !it.isConstructor }
            methods.singleOrNull()?.let { return issueAnchorOf(it) }
            methods.firstOrNull { it.parameterList.parametersCount == 0 }?.let { return issueAnchorOf(it) }
            return javaClass.findFieldByName(name, true)?.let { issueAnchorOf(it) }
        }

        private fun KaSession.reportPlatformExpressionUsage(
            expression: KtExpression,
            expectedType: KaType,
            actualType: KaType,
            anchor: IssueAnchor? = null,
            role: String = "expression",
        ) {
            val content = if (expression.parent.expectedType != null) {
                expression.parent.text!!
            } else {
                expression.text
            }
            context.reportIssue(
                UncertainNullablePlatformExpressionUsageIssue(
                    expression.filePath,
                    content,
                    expression.startPosition,
                    expectedType.toString(),
                    actualType.toString(),
                    expression.smartCastInfo?.smartCastType?.render(position = Variance.INVARIANT)
                        ?: "no smart cast",
                    anchor = anchor,
                    anchorRole = if (anchor != null) role else null
                )
            )
        }

        override fun visitProperty(property: KtProperty) {
            if (property.isLocal) return super.visitProperty(property)
            tryReportProperty(property)
            super.visitProperty(property)
        }

        private fun KaSession.tryReportProperty(property: KaVariableSymbol, explicitAnchor: IssueAnchor? = null) {
            val inferred = context.nullabilityOf(property)
            if (inferred == JavaNullability.NONNULL) return
            // skip libraries
            if (property.containingFile == null) return
            val propertyType = property.returnType
            if (propertyType.isFlexibleRecursive()) {
                val psi = property.psi
                if (context.skipUnresolved(psi, propertyType)) return
                val ktProperty = psi as? KtProperty
                val anchor = ktProperty?.initializer?.let { anchorOfExpression(it) }
                    ?: ktProperty?.getter?.bodyExpression?.let { anchorOfExpression(it) }
                    ?: explicitAnchor
                    ?: issueAnchorOf(property)
                //found platform type
                context.reportIssue(
                    UncertainNullablePlatformTypeInPropertyIssue(
                        psi?.filePath ?: "unknown file",
                        psi?.text ?: "unknown text",
                        property.name.toString(),
                        psi?.startPosition ?: (-1 to 0),
                        propertyType.upperBoundIfFlexible().toString(),
                        propertyType.lowerBoundIfFlexible().toString(),
                        property.isTopLevel,
                        property.isLocal,
                        anchor = anchor
                    )
                )
            }
            return
        }

        private fun tryReportProperty(property: KtProperty) {
            analyze { tryReportProperty(property.symbol) }
        }
    }

    companion object {
        context(session: KaSession)
        private fun KaType.isFlexibleRecursive(): Boolean {
            with(session) {
                if (hasFlexibleNullability) return true
                if (this is KaClassType) {
                    return typeArguments.any { it.type?.isFlexibleRecursive() == true }
                }
                return false
            }
        }

        @JvmStatic
        private val logger = LoggerFactory.getLogger(UncertainNullablePlatformTypeProcessor::class.java)
    }
}
