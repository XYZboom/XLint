package com.github.tnoalex.processor.kotlin.withJava

import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyIssue
import com.github.tnoalex.processor.utils.filePath
import com.github.tnoalex.processor.utils.startPosition
import com.intellij.lang.Language
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.issueAnchorOf
import io.github.xyzboom.xlint.analysis.nullabilityOf
import io.github.xyzboom.xlint.analysis.isJavaCallable
import io.github.xyzboom.xlint.annotations.Processor
import io.github.xyzboom.xlint.processor.IKotlinProcessor
import io.github.xyzboom.xlint.visitor.KtXLintTreeVisitorVoid
import io.github.xyzboom.xlint.visitor.analyze
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.scopes.scope
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.containingClass
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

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
            val javaOverridden = kotlinSymbol.directlyOverriddenSymbols
                .firstOrNull { it.isJavaCallable() }
                ?: kotlinSymbol.allOverriddenSymbols
                    .firstOrNull { it.isJavaCallable() }
                // Annotated Java stubs can make the override incompatible (for example a
                // non-null Kotlin parameter overriding a @Nullable Java parameter), in which
                // case KAA resolves no overridden symbols; still resolve the Java declaration.
                ?: findJavaSupertypeFunction(function)

            val javaFunction = javaOverridden as? KaFunctionSymbol ?: return
            val kotlinParameters = kotlinSymbol.valueParameters
            val javaParameters = javaFunction.valueParameters
            if (kotlinParameters.size != javaParameters.size) return

            val anchor = issueAnchorOf(javaFunction) ?: issueAnchorOf(javaFunction.psi)
            val classFqName = function.containingClass()?.fqName?.asString() ?: "anonymous kotlin class"
            val functionName = function.name ?: "anonymous kotlin function"
            for (index in kotlinParameters.indices) {
                val kotlinType = kotlinParameters[index].returnType
                val javaType = javaParameters[index].returnType
                if (context.skipUnresolved(function.valueParameters[index], kotlinType, javaType)) continue
                if (!kotlinType.isNullable && isInconsistent(
                        javaFunction,
                        Element.Parameter(index),
                        javaType,
                    )
                ) {
                    val position = function.valueParameters[index].startPosition
                    context.reportIssue(
                        KotlinInheritJavaNullabilityInconsistencyIssue(
                            function.filePath,
                            classFqName,
                            functionName,
                            position,
                            index,
                            false,
                            anchor = anchor
                        )
                    )
                }
            }
            if (context.skipUnresolved(function.typeReference ?: function, kotlinSymbol.returnType, javaFunction.returnType)) return
            val returnTypeInconsistent =
                !kotlinSymbol.returnType.isNullable && isInconsistent(
                    javaFunction,
                    Element.Return,
                    javaFunction.returnType,
                )
            if (returnTypeInconsistent) {
                val position = function.typeReference?.startPosition ?: function.startPosition
                context.reportIssue(
                    KotlinInheritJavaNullabilityInconsistencyIssue(
                        function.filePath,
                        classFqName,
                        functionName,
                        position,
                        null,
                        true,
                        anchor = anchor
                    )
                )
            }
        }

        @OptIn(KaExperimentalApi::class)
        private fun KaSession.findJavaSupertypeFunction(function: KtNamedFunction): KaCallableSymbol? {
            val owner = function.containingClassOrObject?.symbol as? KaClassSymbol ?: return null
            val name = function.name?.let(Name::identifier) ?: return null
            val parameterCount = function.valueParameters.size
            return owner.superTypes
                .asSequence()
                .flatMap { (it.scope?.getCallableSignatures(listOf(name)) ?: emptySequence()).asSequence() }
                .map { it.symbol }
                .filterIsInstance<KaFunctionSymbol>()
                .filter { it.isJavaCallable() && it.valueParameters.size == parameterCount }
                .distinctBy { it.psi }
                .singleOrNull()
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
