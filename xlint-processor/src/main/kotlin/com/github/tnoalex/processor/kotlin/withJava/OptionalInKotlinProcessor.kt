package com.github.tnoalex.processor.kotlin.withJava

import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.kotlin.withJava.optional.OptionalUsageIssue
import com.github.tnoalex.issues.kotlin.withJava.optional.ParameterOptionalIssue
import com.github.tnoalex.issues.kotlin.withJava.optional.PropertyIsOptionalIssue
import com.github.tnoalex.issues.kotlin.withJava.optional.ReturnOptionalIssue
import com.github.tnoalex.processor.utils.checkAnyRecursively
import com.github.tnoalex.processor.utils.filePath
import com.github.tnoalex.processor.utils.startPosition
import com.intellij.lang.Language
import com.intellij.lang.java.JavaLanguage
import com.intellij.psi.PsiElement
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.analysis.toJavaMethodSubject
import io.github.xyzboom.xlint.annotations.Processor
import io.github.xyzboom.xlint.processor.IKotlinProcessor
import io.github.xyzboom.xlint.visitor.KtXLintTreeVisitorVoid
import io.github.xyzboom.xlint.visitor.analyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.KaSuccessCallInfo
import org.jetbrains.kotlin.analysis.api.resolution.KaVariableAccessCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.psiUtil.containingClass
import org.slf4j.LoggerFactory

@Processor
class OptionalInKotlinProcessor : IKotlinProcessor {
    override val severity: Severity = Severity.CODE_SMELL
    override val supportLanguage: List<Language>
        get() = listOf(JavaLanguage.INSTANCE, KotlinLanguage.INSTANCE)

    context(context: XLintContext)
    override fun process(file: KtFile) {
        file.accept(Visitor(context))
    }

    private class Visitor(context: XLintContext) : KtXLintTreeVisitorVoid(context) {
        private val declarationLines = HashSet<Int>()
        private val expressionLines = HashSet<Int>()

        override fun visitParameter(parameter: KtParameter) {
            if (parameter.hasValOrVar()) {
                analyze {
                    checkPropertyParameter(parameter)
                }
            }
            super.visitParameter(parameter)
        }

        override fun visitProperty(property: KtProperty) {
            analyze {
                checkProperty(property)
            }
            super.visitProperty(property)
        }

        override fun visitNamedFunction(function: KtNamedFunction) {
            checkFunction(function)
            super.visitNamedFunction(function)
        }

        override fun visitCallExpression(expression: KtCallExpression) {
            analyze {
                checkOptionalUsage(expression)
            }
            super.visitCallExpression(expression)
        }

        override fun visitDotQualifiedExpression(expression: KtDotQualifiedExpression) {
            analyze {
                checkOptionalUsage(expression)
            }
            super.visitDotQualifiedExpression(expression)
        }

        private fun checkFunction(function: KtNamedFunction) {
            analyze {
                checkReturnType(function)
                checkParameters(function)
            }
        }

        private fun KaSession.checkReturnType(function: KtNamedFunction) {
            val returnType = function.symbol.returnType
            if (checkAnyRecursively(returnType) { isOptional(it) }) {
                val position = function.startPosition
                declarationLines.add(position.first)
                context.reportIssue(
                    ReturnOptionalIssue(
                        function.filePath,
                        function.containingClass()?.fqName?.asString() ?: "anonymous kotlin class",
                        function.name ?: "anonymous kotlin function",
                        position
                    )
                )
            }
        }

        private fun KaSession.checkParameters(function: KtNamedFunction) {
            val valueParameters = function.valueParameters
            val classFqName = function.containingClass()?.fqName?.asString() ?: "anonymous kotlin class"
            val functionName = function.name ?: "anonymous kotlin function"
            for ((index, parameter) in valueParameters.withIndex()) {
                val parameterType = parameter.symbol.returnType
                if (checkAnyRecursively(parameterType) { isOptional(it) }) {
                    val position = parameter.startPosition
                    declarationLines.add(position.first)
                    context.reportIssue(
                        ParameterOptionalIssue(
                            function.filePath,
                            classFqName,
                            functionName,
                            position,
                            listOf(index)
                        )
                    )
                }
            }
        }

        private fun KaSession.isOptional(kotlinType: KaType): Boolean {
            return kotlinType.classId == OPTIONAL_CLASS_ID ||
                    kotlinType.upperBoundIfFlexible().classId == OPTIONAL_CLASS_ID ||
                    kotlinType.lowerBoundIfFlexible().classId == OPTIONAL_CLASS_ID
        }

        private fun KaSession.checkProperty(property: KtProperty) {
            val propertyType = property.symbol.returnType
            if (checkAnyRecursively(propertyType) { isOptional(it) }) {
                val position = property.startPosition
                declarationLines.add(position.first)
                context.reportIssue(
                    PropertyIsOptionalIssue(
                        property.filePath,
                        property.name ?: "anonymous property",
                        position,
                        property.isTopLevel,
                        property.isLocal
                    )
                )
            }
        }

        private fun KaSession.checkPropertyParameter(parameter: KtParameter) {
            val parameterType = parameter.symbol.returnType
            if (checkAnyRecursively(parameterType) { isOptional(it) }) {
                val position = parameter.startPosition
                declarationLines.add(position.first)
                context.reportIssue(
                    PropertyIsOptionalIssue(
                        parameter.filePath,
                        parameter.name ?: "anonymous property",
                        position
                    )
                )
            }
        }

        private fun KaSession.checkOptionalUsage(expression: KtExpression) {
            val callInfo = expression.resolveToCall() as? KaSuccessCallInfo ?: return
            val symbol = when (val call = callInfo.call) {
                is KaFunctionCall<*> -> call.symbol as? KaCallableSymbol
                is KaVariableAccessCall -> call.symbol as? KaCallableSymbol
                else -> null
            } ?: return
            if (symbol.callableId?.classId != OPTIONAL_CLASS_ID) return
            if (isDirectJavaOptionalArgument(expression)) return
            val position = expression.startPosition
            val line = position.first
            if (line == 0 || line in declarationLines || !expressionLines.add(line)) return
            context.reportIssue(
                OptionalUsageIssue(
                    expression.filePath,
                    expression.text ?: "Optional",
                    position
                )
            )
        }

        /**
         * Kotlin sometimes has to materialize a java.util.Optional solely to
         * satisfy a Java method parameter. That is an unavoidable interop
         * boundary, not an Optional leaking into Kotlin code.
         */
        private fun KaSession.isDirectJavaOptionalArgument(expression: KtExpression): Boolean {
            var current: PsiElement = expression
            while (true) {
                val parent = current.parent ?: return false
                if (parent is KtValueArgument) {
                    return isJavaOptionalParameterArgument(parent)
                }
                if (parent !is KtExpression) return false
                current = parent
            }
        }

        private fun KaSession.isJavaOptionalParameterArgument(argument: KtValueArgument): Boolean {
            val argumentList = argument.parent as? KtValueArgumentList ?: return false
            val callExpression = argumentList.parent as? KtCallExpression ?: return false
            val callSite = callExpression.parent as? KtQualifiedExpression ?: callExpression
            val callInfo = callSite.resolveToCall() as? KaSuccessCallInfo ?: return false
            val functionCall = callInfo.call as? KaFunctionCall<*> ?: return false
            val functionSymbol = functionCall.symbol
            if (functionSymbol.toJavaMethodSubject() == null) return false

            val argumentName = argument.getArgumentName()?.asName?.asString()
            val parameter = if (argumentName != null) {
                functionSymbol.valueParameters.firstOrNull { it.name.asString() == argumentName }
            } else {
                functionSymbol.valueParameters.getOrNull(callExpression.valueArguments.indexOf(argument))
            } ?: return false
            return checkAnyRecursively(parameter.returnType) { isOptional(it) }
        }
    }

    companion object {
        @JvmStatic
        private val logger = LoggerFactory.getLogger(UncertainNullablePlatformTypeProcessor::class.java)

        private val OPTIONAL_CLASS_ID = ClassId.fromString("java/util/Optional")
    }
}
