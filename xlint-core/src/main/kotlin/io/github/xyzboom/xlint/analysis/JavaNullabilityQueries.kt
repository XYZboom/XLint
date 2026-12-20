package io.github.xyzboom.xlint.analysis

import com.intellij.psi.PsiArrayAccessExpression
import com.intellij.psi.PsiAssignmentExpression
import com.intellij.psi.PsiBinaryExpression
import com.intellij.psi.PsiBreakStatement
import com.intellij.psi.PsiCatchSection
import com.intellij.psi.PsiClassObjectAccessExpression
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiCodeBlock
import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiCompiledFile
import com.intellij.psi.PsiConditionalExpression
import com.intellij.psi.PsiContinueStatement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiField
import com.intellij.psi.PsiIfStatement
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiLocalVariable
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiParenthesizedExpression
import com.intellij.psi.PsiPolyadicExpression
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiReturnStatement
import com.intellij.psi.PsiStatement
import com.intellij.psi.PsiSuperExpression
import com.intellij.psi.PsiThisExpression
import com.intellij.psi.PsiThrowStatement
import com.intellij.psi.PsiTypeCastExpression
import com.intellij.psi.PsiVariable
import com.intellij.psi.util.PsiTreeUtil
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
import org.jetbrains.kotlin.analysis.api.symbols.name
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtWhenExpression

/**
 * Unified entry points for querying Java declaration nullability.
 *
 * Rules should use these helpers instead of resolving [Subject] and [Element]
 * manually, so that PSI elements, Kotlin Analysis API symbols and Kotlin
 * expressions all go through the same mapping and backend fallback rules.
 */

fun XLintContext.nullabilityOf(psiElement: PsiElement?): JavaNullability {
    return when (psiElement) {
        is PsiMethod -> queryJavaMethodNullability(psiElement, Element.Return)

        is PsiField -> queryJavaFieldNullability(psiElement)

        is PsiParameter -> {
            val method = psiElement.declarationScope as? PsiMethod
                ?: return if (psiElement.declarationScope is PsiCatchSection) {
                    JavaNullability.NONNULL
                } else {
                    JavaNullability.UNKNOWN
                }
            val index = method.parameterList.parameters.indexOf(psiElement)
            if (index < 0) return JavaNullability.UNKNOWN
            queryJavaMethodNullability(method, Element.Parameter(index))
        }

        is PsiExpression -> queryJavaExpressionNullability(psiElement, HashSet())

        else -> JavaNullability.UNKNOWN
    }
}

/**
 * Infers nullability of Java expressions without inventing model facts:
 * literals/new/this are non-null, local variables follow their single
 * initializer, casts/conditionals preserve nullability, and method/field
 * references use the configured nullability backend.
 */
private fun XLintContext.queryJavaExpressionNullability(
    expression: PsiExpression,
    visited: MutableSet<PsiElement>,
): JavaNullability {
    if (!visited.add(expression)) return JavaNullability.UNKNOWN
    return when (expression) {
        is PsiLiteralExpression -> {
            if (expression.value == null) JavaNullability.NULLABLE else JavaNullability.NONNULL
        }

        is PsiNewExpression,
        is PsiThisExpression,
        is PsiSuperExpression,
        is PsiClassObjectAccessExpression,
        -> JavaNullability.NONNULL

        is PsiParenthesizedExpression -> expression.expression
            ?.let { queryJavaExpressionNullability(it, visited) }
            ?: JavaNullability.UNKNOWN

        is PsiTypeCastExpression -> expression.operand
            ?.let { queryJavaExpressionNullability(it, visited) }
            ?: JavaNullability.UNKNOWN

        is PsiConditionalExpression -> {
            if (expression.type is PsiPrimitiveType) {
                JavaNullability.NONNULL
            } else {
                val thenValue = expression.thenExpression
                    ?.let { queryJavaExpressionNullability(it, visited) }
                    ?: JavaNullability.UNKNOWN
                val elseValue = expression.elseExpression
                    ?.let { queryJavaExpressionNullability(it, visited) }
                    ?: JavaNullability.UNKNOWN
                mergeJavaNullability(listOf(thenValue, elseValue))
            }
        }

        is PsiMethodCallExpression -> {
            val method = expression.resolveMethod()
            if (method == null) {
                if (expression.type is PsiPrimitiveType) JavaNullability.NONNULL else JavaNullability.UNKNOWN
            } else if (method.returnType is PsiPrimitiveType) {
                JavaNullability.NONNULL
            } else {
                queryJavaMethodNullability(method, Element.Return)
            }
        }

        is PsiReferenceExpression -> {
            val target = expression.resolve()
            if ((target is PsiLocalVariable || target is PsiParameter || target is PsiField) &&
                isProvenNonNullByGuard(expression, target)
            ) {
                return JavaNullability.NONNULL
            }
            when (target) {
                is PsiEnumConstant -> JavaNullability.NONNULL
                is PsiField -> {
                    val type = target.type
                    when {
                        target.containingClass?.isEnum == true -> JavaNullability.NONNULL
                        type is PsiPrimitiveType -> JavaNullability.NONNULL
                        type is PsiClassType && type.resolve()?.isEnum == true &&
                            target.hasModifierProperty(com.intellij.psi.PsiModifier.STATIC) &&
                            target.hasModifierProperty(com.intellij.psi.PsiModifier.FINAL) -> JavaNullability.NONNULL
                        type is PsiClassType && type.resolve()?.qualifiedName != null &&
                            type.resolve()?.qualifiedName == target.containingClass?.qualifiedName ->
                            JavaNullability.NONNULL
                        else -> nullabilityOf(target)
                    }
                }

                is PsiLocalVariable -> queryJavaLocalNullability(target, visited)
                is PsiParameter -> when {
                    target.type is PsiPrimitiveType -> JavaNullability.NONNULL
                    target.declarationScope is PsiCatchSection -> JavaNullability.NONNULL
                    else -> nullabilityOf(target)
                }

                else -> JavaNullability.UNKNOWN
            }
        }

        is PsiBinaryExpression -> {
            if (expression.type is PsiPrimitiveType ||
                expression.type?.canonicalText == "java.lang.String"
            ) {
                JavaNullability.NONNULL
            } else {
                JavaNullability.UNKNOWN
            }
        }

        is PsiPolyadicExpression -> {
            if (expression.type is PsiPrimitiveType) JavaNullability.NONNULL else JavaNullability.UNKNOWN
        }

        is PsiArrayAccessExpression -> {
            if (expression.type is PsiPrimitiveType) JavaNullability.NONNULL else JavaNullability.UNKNOWN
        }

        else -> if (expression.type is PsiPrimitiveType) JavaNullability.NONNULL else JavaNullability.UNKNOWN
    }
}

private fun isProvenNonNullByGuard(expression: PsiExpression, target: PsiElement): Boolean {
    var ancestor: PsiElement? = expression
    while (ancestor != null) {
        if (ancestor is PsiIfStatement) {
            val condition = ancestor.condition
            val thenBranch = ancestor.thenBranch
            val elseBranch = ancestor.elseBranch
            val thenContains = thenBranch?.let { PsiTreeUtil.isAncestor(it, expression, false) } == true
            val elseContains = elseBranch?.let { PsiTreeUtil.isAncestor(it, expression, false) } == true
            val conditionNonNull = isNullCheckCondition(condition, target, negated = false)
            val conditionNull = isNullCheckCondition(condition, target, negated = true)
            if (thenContains && conditionNonNull) return true
            if (elseContains && conditionNull) return true
        }
        if (ancestor is PsiCodeBlock) {
            var statement: PsiElement? = expression
            while (statement != null && statement.parent != ancestor) statement = statement.parent
            var previous = statement?.prevSibling
            while (previous != null) {
                if (previous is PsiIfStatement) {
                    val condition = previous.condition
                    val thenBranch = previous.thenBranch
                    if (isNullCheckCondition(condition, target, negated = true) &&
                        thenBranch?.let(::terminatesControlFlow) == true
                    ) {
                        return true
                    }
                }
                previous = previous.prevSibling
            }
        }
        ancestor = ancestor.parent
    }
    return false
}

private fun isNullCheckCondition(
    condition: PsiExpression?,
    target: PsiElement,
    negated: Boolean,
): Boolean {
    val binary = condition as? PsiBinaryExpression ?: return false
    val token = binary.operationSign.text
    val expectsEqual = if (negated) token == "==" else token == "!="
    if (!expectsEqual) return false
    val left = binary.lOperand
    val right = binary.rOperand
    val leftRef = (left as? PsiReferenceExpression)?.resolve()
    val rightRef = (right as? PsiReferenceExpression)?.resolve()
    val leftIsTarget = leftRef == target
    val rightIsTarget = rightRef == target
    val otherIsNull = if (leftIsTarget) isNullLiteral(right) else isNullLiteral(left)
    return (leftIsTarget || rightIsTarget) && otherIsNull
}

private fun isNullLiteral(expression: PsiExpression?): Boolean {
    return expression is PsiLiteralExpression && expression.value == null
}

private fun terminatesControlFlow(statement: PsiStatement): Boolean {
    return statement is PsiReturnStatement ||
        statement is PsiThrowStatement ||
        statement is PsiContinueStatement ||
        statement is PsiBreakStatement
}

private fun XLintContext.queryJavaLocalNullability(
    variable: PsiLocalVariable,
    visited: MutableSet<PsiElement>,
): JavaNullability {
    if (variable.type is PsiPrimitiveType) return JavaNullability.NONNULL
    if (!visited.add(variable)) return JavaNullability.UNKNOWN
    val initializer = variable.initializer ?: return JavaNullability.UNKNOWN
    if (!isSingleAssigned(variable)) return JavaNullability.UNKNOWN
    return queryJavaExpressionNullability(initializer, visited)
}

private fun isSingleAssigned(variable: PsiVariable): Boolean {
    if (variable.hasModifierProperty(com.intellij.psi.PsiModifier.FINAL)) return true
    val method = PsiTreeUtil.getParentOfType(variable, PsiMethod::class.java) ?: return false
    return PsiTreeUtil.findChildrenOfType(method, PsiAssignmentExpression::class.java)
        .none { (it.lExpression as? PsiReferenceExpression)?.resolve() == variable }
}

private fun mergeJavaNullability(values: Collection<JavaNullability>): JavaNullability {
    if (values.isEmpty()) return JavaNullability.UNKNOWN
    if (values.any { it == JavaNullability.NULLABLE }) return JavaNullability.NULLABLE
    if (values.all { it == JavaNullability.NONNULL }) return JavaNullability.NONNULL
    return JavaNullability.UNKNOWN
}

/**
 * Queries a Java method fact, falling back to overridden methods when the
 * declaring class has no direct fact. Kotlin sees inherited Java methods
 * through fake-override symbols whose PSI class can be the concrete subclass
 * (for example AppCompatActivity.findViewById), while nullability models are
 * keyed by the declaring Java class (Activity/View.findViewById).
 */
private fun XLintContext.queryJavaMethodNullability(
    method: PsiMethod,
    element: Element,
    overrideDefaults: Boolean = false,
): JavaNullability {
    val subject = method.toJavaMethodSubject()
    val direct = if (subject != null) {
        queryNullability(subject, element, method.nullabilityScope())
    } else {
        JavaNullability.UNKNOWN
    }
    if (direct != JavaNullability.UNKNOWN) return direct
    if (!method.isConstructor) {
        for (superMethod in method.findSuperMethods()) {
            val superSubject = superMethod.toJavaMethodSubject() ?: continue
            val answer = queryNullability(superSubject, element, superMethod.nullabilityScope())
            if (answer != JavaNullability.UNKNOWN) return answer
        }
    }
    // NullAway's optimistic defaults for interactions with unannotated Java
    // code. Calls assume an unannotated parameter may accept null and an
    // unannotated return is non-null. Overrides use the opposite defaults:
    // unannotated super parameters are non-null and unannotated super returns
    // may be null. Explicit annotations/library models above stay authoritative.
    if (method.nullabilityScope() == JavaNullabilityScope.JAR && method.isJavaDeclaration()) {
        return if (overrideDefaults) {
            // An unannotated Java super method with no explicit @Nullable fact is
            // treated optimistically as non-null for override-consistency checks;
            // explicit nullable facts from annotations still win above.
            when (element) {
                Element.Return -> JavaNullability.NONNULL
                is Element.Parameter -> JavaNullability.NONNULL
                else -> JavaNullability.UNKNOWN
            }
        } else {
            when (element) {
                Element.Return -> JavaNullability.NONNULL
                is Element.Parameter -> {
                    val parameter = method.parameterList.parameters.getOrNull(element.index)
                    if (parameter?.type != null && parameter.type !is PsiPrimitiveType) {
                        JavaNullability.NULLABLE
                    } else {
                        JavaNullability.NONNULL
                    }
                }
                else -> JavaNullability.UNKNOWN
            }
        }
    }
    return JavaNullability.UNKNOWN
}

private fun XLintContext.queryJavaFieldNullability(field: PsiField): JavaNullability {
    val subject = field.toJavaFieldSubject()
    val direct = if (subject != null) {
        queryNullability(subject, Element.Field, field.nullabilityScope())
    } else {
        JavaNullability.UNKNOWN
    }
    if (direct != JavaNullability.UNKNOWN) return direct
    if (field.nullabilityScope() == JavaNullabilityScope.JAR && field.isJavaDeclaration()) {
        return JavaNullability.NONNULL
    }
    return JavaNullability.UNKNOWN
}

private fun PsiElement.isJavaDeclaration(): Boolean {
    return this is PsiCompiledElement || containingFile is PsiJavaFile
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
        is KaSyntheticJavaPropertySymbol -> {
            val getterMethod = symbol.javaGetterSymbol.psi as? PsiMethod
            if (getterMethod != null) {
                queryJavaMethodNullability(getterMethod, Element.Return)
            } else {
                symbol.toJavaGetterSubject()
                    ?.let { queryNullability(it, Element.Return, symbol.javaGetterSymbol.nullabilityScope()) }
                    ?: JavaNullability.UNKNOWN
            }
        }

        is KaJavaFieldSymbol -> {
            val field = symbol.psi as? PsiField
            val direct = symbol.toJavaFieldSubject()
                ?.let { queryNullability(it, Element.Field, symbol.nullabilityScope()) }
                ?: JavaNullability.UNKNOWN
            if (direct != JavaNullability.UNKNOWN) {
                direct
            } else if (field != null) {
                queryJavaFieldNullability(field)
            } else {
                JavaNullability.UNKNOWN
            }
        }

        else -> JavaNullability.UNKNOWN
    }
    if (direct != JavaNullability.UNKNOWN) return direct
    return session.nullabilityOfInitializer(this, symbol, visited)
}

fun XLintContext.nullabilityOf(symbol: KaCallableSymbol, element: Element): JavaNullability {
    val method = symbol.psi as? PsiMethod ?: return JavaNullability.UNKNOWN
    return queryJavaMethodNullability(method, element)
}

/**
 * Queries the nullability of an overridden Java method using NullAway's
 * optimistic override defaults for unannotated Java code (non-null parameters,
 * nullable return), falling back to explicit facts/library models first.
 */
fun XLintContext.nullabilityOfJavaOverride(symbol: KaCallableSymbol, element: Element): JavaNullability {
    val method = symbol.psi as? PsiMethod ?: return JavaNullability.UNKNOWN
    return queryJavaMethodNullability(method, element, overrideDefaults = true)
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
    val expressionType = expression.expressionType
    if (expressionType != null &&
        !expressionType.isMarkedNullable &&
        !isFlexibleNullabilityRecursive(expressionType)
    ) {
        return JavaNullability.NONNULL
    }
    when (expression) {
        is KtParenthesizedExpression -> {
            return expression.expression?.let { nullabilityOf(context, it, visited) }
                ?: JavaNullability.UNKNOWN
        }

        is KtBlockExpression -> {
            val last = expression.statements.lastOrNull() as? KtExpression
            return last?.let { nullabilityOf(context, it, visited) } ?: JavaNullability.UNKNOWN
        }

        is KtWhenExpression -> {
            val branchValues = expression.entries.mapNotNull { entry ->
                entry.expression?.let { nullabilityOf(context, it, visited) }
            }
            if (branchValues.isEmpty()) return JavaNullability.UNKNOWN
            return mergeJavaNullability(branchValues)
        }

        is KtIfExpression -> {
            val thenExpression = expression.then
            val elseExpression = expression.`else`
            if (elseExpression == null) return JavaNullability.UNKNOWN
            val thenValue = thenExpression?.let { nullabilityOf(context, it, visited) }
                ?: JavaNullability.UNKNOWN
            val elseValue = nullabilityOf(context, elseExpression, visited)
            return mergeJavaNullability(listOf(thenValue, elseValue))
        }

        is KtTryExpression -> {
            val tryBlock = expression.tryBlock
            val tryValue = tryBlock?.let { nullabilityOf(context, it, visited) }
                ?: JavaNullability.UNKNOWN
            if (tryValue == JavaNullability.UNKNOWN) return JavaNullability.UNKNOWN
            val values = ArrayList<JavaNullability>()
            values += tryValue
            for (catchClause in expression.catchClauses) {
                val body = catchClause.catchBody as? KtBlockExpression ?: continue
                val last = body.statements.lastOrNull()
                if (last is KtThrowExpression) continue
                val catchValue = nullabilityOf(context, body, visited)
                if (catchValue == JavaNullability.UNKNOWN) return JavaNullability.UNKNOWN
                values += catchValue
            }
            return mergeJavaNullability(values)
        }

        is KtBinaryExpression -> {
            if (expression.operationToken == KtTokens.ELVIS) {
                val left = expression.left?.let { nullabilityOf(context, it, visited) }
                    ?: JavaNullability.UNKNOWN
                val right = expression.right?.let { nullabilityOf(context, it, visited) }
                    ?: JavaNullability.UNKNOWN
                if (right == JavaNullability.NONNULL) return JavaNullability.NONNULL
                return mergeJavaNullability(listOf(left, right))
            }
        }

        is KtDotQualifiedExpression -> {
            val callInfo = expression.resolveToCall()
            if (callInfo is KaSuccessCallInfo) {
                val call = callInfo.call
                if (call is KaFunctionCall<*>) {
                    val symbol = call.symbol
                    val name = symbol.name?.asString()
                    if ((name == "apply" || name == "also") &&
                        symbol.callableId?.packageName?.asString() == "kotlin"
                    ) {
                        return nullabilityOf(context, expression.receiverExpression, visited)
                    }
                    return context.nullabilityOf(symbol, Element.Return)
                }
                if (call is KaVariableAccessCall) {
                    return context.nullabilityOfVariable(call.symbol, visited)
                }
            }
            return JavaNullability.UNKNOWN
        }

        else -> {}
    }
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
    if (property.isVar && !property.isLocal && !property.hasModifier(KtTokens.PRIVATE_KEYWORD)) {
        return JavaNullability.UNKNOWN
    }
    val modifiers = property.modifierList
    if (modifiers?.hasModifier(KtTokens.OPEN_KEYWORD) == true ||
        modifiers?.hasModifier(KtTokens.OVERRIDE_KEYWORD) == true
    ) {
        return JavaNullability.UNKNOWN
    }
    if (!symbol.returnType.hasFlexibleNullability) return JavaNullability.UNKNOWN
    if (!visited.add(property)) return JavaNullability.UNKNOWN
    val initializer = property.initializer ?: return JavaNullability.UNKNOWN
    val initialValue = nullabilityOf(context, initializer, visited)
    if (!property.isVar) return initialValue
    val container = (property.parent as? KtBlockExpression)
        ?: (property.parent as? org.jetbrains.kotlin.psi.KtClassBody)
        ?: return JavaNullability.UNKNOWN
    val values = ArrayList<JavaNullability>()
    values += initialValue
    var allKnown = initialValue != JavaNullability.UNKNOWN
    container.accept(object : KtTreeVisitorVoid() {
        override fun visitBinaryExpression(expression: KtBinaryExpression) {
            if (expression.operationToken == KtTokens.EQ) {
                val left = expression.left as? KtNameReferenceExpression
                if (left?.getReferencedName() == property.name) {
                    val right = expression.right
                    val value = right?.let { nullabilityOf(context, it, visited) }
                        ?: JavaNullability.UNKNOWN
                    if (value == JavaNullability.UNKNOWN) {
                        allKnown = false
                    } else {
                        values += value
                    }
                }
            }
            super.visitBinaryExpression(expression)
        }
    })
    return if (allKnown) mergeJavaNullability(values) else JavaNullability.UNKNOWN
}

private fun KaSession.isFlexibleNullabilityRecursive(type: KaType): Boolean {
    if (type.hasFlexibleNullability) return true
    if (type is KaClassType) {
        return type.typeArguments.any { arg ->
            arg.type?.let { isFlexibleNullabilityRecursive(it) } == true
        }
    }
    return false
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
