package com.github.tnoalex.processor.kotlin.withJava

import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyIssue
import com.github.tnoalex.processor.utils.filePath
import com.github.tnoalex.processor.utils.startPosition
import com.intellij.lang.Language
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.issueAnchorOf
import io.github.xyzboom.xlint.analysis.kaaTypeNullability
import io.github.xyzboom.xlint.analysis.nullabilityOf
import io.github.xyzboom.xlint.analysis.isJavaCallable
import io.github.xyzboom.xlint.annotations.Processor
import io.github.xyzboom.xlint.processor.IKotlinProcessor
import io.github.xyzboom.xlint.visitor.KtXLintTreeVisitorVoid
import io.github.xyzboom.xlint.visitor.analyze
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.scopes.scope
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.containingClass
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.types.Variance

@Processor
class KotlinInheritJavaNullabilityInconsistencyProcessor : IKotlinProcessor {
    override val severity: Severity = Severity.CODE_SMELL
    override val supportLanguage: List<Language>
        get() = listOf(KotlinLanguage.INSTANCE)

    context(context: XLintContext)
    override fun process(file: KtFile) {
        file.accept(Visitor(context))
    }

    private class Visitor(context: XLintContext) : KtXLintTreeVisitorVoid(context) {
        override fun visitNamedFunction(function: KtNamedFunction) {
            if (function.hasModifier(KtTokens.OVERRIDE_KEYWORD)) {
                analyze { checkOverride(function) }
            }
            super.visitNamedFunction(function)
        }

        @OptIn(KaExperimentalApi::class)
        private fun KaSession.checkOverride(function: KtNamedFunction) {
            val kotlinSymbol = function.symbol
            val overridden = kotlinSymbol.directlyOverriddenSymbols.firstOrNull { it.isJavaCallable() }
                ?: kotlinSymbol.allOverriddenSymbols.firstOrNull { it.isJavaCallable() }
            // The scope signature retains the arguments supplied to the Java supertype.
            // Annotated stubs can make the override incompatible and leave the symbol graph empty.
            val signature = findJavaSignature(function, overridden)
            val javaFunction = (overridden ?: signature?.symbol) as? KaFunctionSymbol ?: return
            if (kotlinSymbol.valueParameters.size != javaFunction.valueParameters.size) return

            val anchor = issueAnchorOf(javaFunction) ?: issueAnchorOf(javaFunction.psi)
            val classFqName = function.containingClass()?.fqName?.asString() ?: "anonymous kotlin class"
            val functionName = function.name ?: "anonymous kotlin function"

            fun check(index: Int?, kotlinType: KaType, javaType: KaType, substituted: KaType?) {
                val position = if (index == null) {
                    function.typeReference?.startPosition ?: function.startPosition
                } else {
                    function.valueParameters[index].startPosition
                }

                fun report(detail: String? = null, confidence: ConfidenceLevel = ConfidenceLevel.LOW) {
                    context.reportIssue(
                        KotlinInheritJavaNullabilityInconsistencyIssue(
                            function.filePath, classFqName, functionName, position, index, index == null,
                            anchor = anchor, detail = detail, confidence = confidence
                        )
                    )
                }

                val element = if (index == null) Element.Return else Element.Parameter(index)
                if (!kotlinType.isNullable && isInconsistent(javaFunction, element, javaType)) report()
                checkArguments(kotlinType, substituted ?: javaType, "") { path, contract, nullable ->
                    val actual = if (nullable) "NULLABLE" else "NONNULL"
                    val confidence = if (contract == JavaNullability.UNKNOWN) ConfidenceLevel.LOW else ConfidenceLevel.HIGH
                    val role = if (index == null) "return" else "parameter[$index]"
                    report("$role$path $contract -> $actual", confidence)
                }
            }

            for ((index, parameter) in kotlinSymbol.valueParameters.withIndex()) {
                check(
                    index, parameter.returnType, javaFunction.valueParameters[index].returnType,
                    signature?.valueParameters?.get(index)?.returnType
                )
            }
            check(null, kotlinSymbol.returnType, javaFunction.returnType, signature?.returnType)
        }

        @OptIn(KaExperimentalApi::class)
        private fun KaSession.findJavaSignature(
            function: KtNamedFunction,
            overridden: KaCallableSymbol?,
        ): KaFunctionSignature<*>? {
            val owner = function.containingClassOrObject?.symbol as? KaClassSymbol ?: return null
            val name = function.name?.let(Name::identifier) ?: return null
            val parameters = function.symbol.valueParameters
            val candidates = owner.superTypes.asSequence()
                .flatMap { it.scope?.getCallableSignatures(listOf(name)) ?: emptySequence() }
                .filterIsInstance<KaFunctionSignature<*>>()
                .filter { it.symbol.isJavaCallable() && it.valueParameters.size == parameters.size }
                .distinctBy { it.symbol }
                .toList()
            if (overridden != null) {
                candidates.firstOrNull { it.symbol == overridden }?.let { return it }
                // Never use an unrelated same-name method when KAA resolved a specific override.
                val declaration = overridden.psi ?: overridden.realPsi ?: return null
                return candidates.singleOrNull { (it.symbol.psi ?: it.symbol.realPsi) == declaration }
            }
            candidates.singleOrNull()?.let { return it }
            // An incompatible override may have same-arity overloads. Compare substituted
            // parameter classifiers, allowing Java's mutable/read-only collection bounds.
            return candidates.singleOrNull { candidate ->
                parameters.indices.all { index ->
                    val kotlin = parameters[index].returnType as? KaClassType ?: return@all false
                    val java = candidate.valueParameters[index].returnType
                    kotlin.classId == (java.lowerBoundIfFlexible() as? KaClassType)?.classId ||
                        kotlin.classId == (java.upperBoundIfFlexible() as? KaClassType)?.classId
                }
            }
        }

        private fun KaSession.checkArguments(
            kotlin: KaType,
            java: KaType,
            path: String,
            report: (String, JavaNullability, Boolean) -> Unit,
        ) {
            val container = kotlin.lowerBoundIfFlexible() as? KaClassType ?: return
            if (container.typeArguments.isEmpty()) return
            val parent = java.lowerBoundIfFlexible() as? KaClassType ?: return
            // KAA models Java arrays as Array<T>, but a component is not a generic argument.
            if (parent.classId == StandardClassIds.Array) return
            val parameters = (container.symbol as? KaNamedClassSymbol)?.typeParameters
            for ((i, projection) in container.typeArguments.withIndex()) {
                val argument = projection as? KaTypeArgumentWithVariance ?: continue
                val inherited = parent.typeArguments.getOrNull(i) as? KaTypeArgumentWithVariance ?: continue
                val child = argument.type
                val bound = inherited.type
                if (child is KaErrorType || bound is KaErrorType) continue
                val contract = kaaTypeNullability(bound)
                val variance = when {
                    argument.variance != Variance.INVARIANT -> argument.variance
                    inherited.variance != Variance.INVARIANT -> inherited.variance
                    else -> parameters?.getOrNull(i)?.variance ?: Variance.INVARIANT
                }
                // Invariant arguments permit both reads and writes.
                val mismatch = if (child.isNullable) {
                    variance != Variance.IN_VARIANCE && contract == JavaNullability.NONNULL
                } else {
                    variance != Variance.OUT_VARIANCE && contract != JavaNullability.NONNULL
                }
                val nested = "$path[$i]"
                if (!child.hasFlexibleNullability && mismatch) report(nested, contract, child.isNullable)
                checkArguments(child, bound, nested, report)
            }
        }

        private fun KaSession.isInconsistent(
            javaFunction: KaFunctionSymbol,
            element: Element,
            javaType: KaType,
        ): Boolean {
            return when (context.nullabilityOf(javaFunction, element)) {
                JavaNullability.NULLABLE -> true
                JavaNullability.NONNULL -> false
                JavaNullability.UNKNOWN -> isNullableOrPlatform(javaType)
            }
        }

        private fun KaSession.isNullableOrPlatform(type: KaType): Boolean {
            if (type.isNullable || type.hasFlexibleNullability) return true
            if (type is KaClassType) {
                return type.typeArguments.any { it.type?.let { isNullableOrPlatform(it) } == true }
            }
            return false
        }
    }
}
