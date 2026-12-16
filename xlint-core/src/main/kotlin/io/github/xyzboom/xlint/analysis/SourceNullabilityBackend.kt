package io.github.xyzboom.xlint.analysis

import com.intellij.psi.JavaRecursiveElementVisitor
import com.intellij.psi.JavaTokenType
import com.intellij.psi.PsiAnonymousClass
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiArrayAccessExpression
import com.intellij.psi.PsiAssignmentExpression
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassObjectAccessExpression
import com.intellij.psi.PsiConditionalExpression
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiField
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiParenthesizedExpression
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiReturnStatement
import com.intellij.psi.PsiThisExpression
import com.intellij.psi.PsiTypeCastExpression
import io.github.xyzboom.xlint.compiler.ICompilerEnvContext

/**
 * Conservative, source-only Java nullability backend.
 *
 * It only reports facts that can be justified from explicit annotations or
 * simple, local source evidence. Any unresolved or ambiguous declaration is
 * left as [JavaNullability.UNKNOWN] so rules fall back to the existing
 * platform-type behavior.
 */
class SourceNullabilityBackend(
    private val javaSourceFilesProvider: () -> Collection<PsiJavaFile>,
) : NullabilityBackend {
    constructor(environment: ICompilerEnvContext) : this({ environment.javaSourceFiles })
    constructor(javaSourceFiles: Collection<PsiJavaFile>) : this({ javaSourceFiles })

    private val model: JavaNullabilityModel by lazy {
        JavaNullabilityModel.fromSnapshot(SourceNullabilityAnalyzer(javaSourceFilesProvider()).analyze())
    }

    override fun snapshot(): JavaNullabilityModel = model

    override fun query(subject: Subject, element: Element): JavaNullability {
        return model.lookup(subject, element)
    }
}

object SourceNullabilityBackendProvider : NullabilityBackendProvider {
    override val id: String = "source"

    override fun create(options: Map<String, String>): NullabilityBackend {
        return SourceNullabilityBackend(emptyList<PsiJavaFile>())
    }

    override fun create(
        options: Map<String, String>,
        environment: ICompilerEnvContext?,
    ): NullabilityBackend {
        return if (environment == null) {
            SourceNullabilityBackend(emptyList<PsiJavaFile>())
        } else {
            SourceNullabilityBackend(environment)
        }
    }
}

/**
 * Analyzes Java PSI without requiring a build system.
 *
 * Inference is deliberately narrow:
 * - explicit Nullable/NonNull/NotNull annotations;
 * - method returns with a single known null/non-null expression class;
 * - fields with a null/non-null initializer or assignment;
 * - direct propagation through fields, getters, and simple method calls;
 * - parameter null checks / direct dereferences for parameter facts.
 *
 * Anything else is [JavaNullability.UNKNOWN].
 */
internal class SourceNullabilityAnalyzer(
    private val javaSourceFiles: Collection<PsiJavaFile>,
) {
    private class KnownFacts(
        val fields: MutableMap<PsiField, JavaNullability>,
        val methods: MutableMap<PsiMethod, JavaNullability>,
        val parameters: MutableMap<PsiParameter, JavaNullability>,
    )

    fun analyze(): NullabilitySnapshot {
        val methods = LinkedHashSet<PsiMethod>()
        val fields = LinkedHashSet<PsiField>()
        for (file in javaSourceFiles) {
            file.accept(object : JavaRecursiveElementVisitor() {
                override fun visitMethod(method: PsiMethod) {
                    methods.add(method)
                    super.visitMethod(method)
                }

                override fun visitField(field: PsiField) {
                    fields.add(field)
                    super.visitField(field)
                }
            })
        }

        val explicitFields = HashMap<PsiField, JavaNullability>()
        val explicitMethods = HashMap<PsiMethod, JavaNullability>()
        val explicitParameters = HashMap<PsiParameter, JavaNullability>()

        for (field in fields) {
            annotationNullability(field)?.let { explicitFields[field] = it }
        }
        for (method in methods) {
            annotationNullability(method)?.let { explicitMethods[method] = it }
            for (parameter in method.parameterList.parameters) {
                annotationNullability(parameter)?.let { explicitParameters[parameter] = it }
            }
        }

        val facts = KnownFacts(explicitFields, explicitMethods, explicitParameters)
        val assignments = collectFieldAssignments(fields)

        // Field/return inference can depend on other fields or methods. Run a
        // small fixed point so simple chains such as getter -> field or
        // method -> method settle, without trying to be a full dataflow engine.
        var changed = true
        var iteration = 0
        while (changed && iteration < 4) {
            changed = false
            iteration++
            for (field in fields) {
                if (explicitFields.containsKey(field)) continue
                val candidate = inferField(field, assignments[field].orEmpty(), facts)
                if (candidate != JavaNullability.UNKNOWN && facts.fields[field] != candidate) {
                    facts.fields[field] = candidate
                    changed = true
                }
            }
        }

        for (method in methods) {
            for ((index, parameter) in method.parameterList.parameters.withIndex()) {
                if (explicitParameters.containsKey(parameter)) continue
                val candidate = inferParameter(method, parameter, index)
                if (candidate != JavaNullability.UNKNOWN) {
                    facts.parameters[parameter] = candidate
                }
            }
        }

        changed = true
        iteration = 0
        while (changed && iteration < 4) {
            changed = false
            iteration++
            for (method in methods) {
                if (explicitMethods.containsKey(method)) continue
                val candidate = inferMethod(method, facts)
                if (candidate != JavaNullability.UNKNOWN && facts.methods[method] != candidate) {
                    facts.methods[method] = candidate
                    changed = true
                }
            }
        }

        val result = ArrayList<NullabilityFact>()
        for ((field, value) in facts.fields) {
            if (value == JavaNullability.UNKNOWN) continue
            val subject = field.toJavaFieldSubject() ?: continue
            result.add(NullabilityFact(subject, Element.Field, value = value))
        }
        for ((method, value) in facts.methods) {
            if (value == JavaNullability.UNKNOWN || method.isConstructor || method.returnType == null) continue
            val subject = method.toJavaMethodSubject() ?: continue
            result.add(NullabilityFact(subject, Element.Return, value = value))
        }
        for ((parameter, value) in facts.parameters) {
            if (value == JavaNullability.UNKNOWN) continue
            val method = parameter.declarationScope as? PsiMethod ?: continue
            val index = method.parameterList.parameters.indexOf(parameter)
            if (index < 0) continue
            val subject = method.toJavaMethodSubject() ?: continue
            result.add(NullabilityFact(subject, Element.Parameter(index), value = value))
        }

        return NullabilitySnapshot(facts = result)
    }

    private fun inferField(
        field: PsiField,
        assignments: List<PsiAssignmentExpression>,
        facts: KnownFacts,
    ): JavaNullability {
        if (field.type is PsiPrimitiveType) return JavaNullability.NONNULL
        val values = ArrayList<JavaNullability>()
        field.initializer?.let { values.add(inferExpression(it, facts)) }
        assignments.forEach { values.add(inferExpression(it.rExpression, facts)) }
        return combine(values)
    }

    private fun inferMethod(method: PsiMethod, facts: KnownFacts): JavaNullability {
        if (method.isConstructor || method.body == null) return JavaNullability.UNKNOWN
        val returnType = method.returnType ?: return JavaNullability.UNKNOWN
        if (returnType is PsiPrimitiveType) {
            return if (returnType.name == "void") JavaNullability.UNKNOWN else JavaNullability.NONNULL
        }
        val returns = collectReturns(method)
        if (returns.isEmpty()) return JavaNullability.UNKNOWN
        return combine(returns.map { inferExpression(it.returnValue, facts) })
    }

    private fun inferParameter(method: PsiMethod, parameter: PsiParameter, index: Int): JavaNullability {
        if (parameter.type is PsiPrimitiveType) return JavaNullability.NONNULL
        if (index < 0 || method.body == null) return JavaNullability.UNKNOWN
        if (hasNullCheck(method, parameter)) return JavaNullability.NULLABLE
        if (isDirectlyDereferenced(method, parameter)) return JavaNullability.NONNULL
        return JavaNullability.UNKNOWN
    }

    private fun inferExpression(expression: PsiExpression?, facts: KnownFacts): JavaNullability {
        if (expression == null) return JavaNullability.UNKNOWN
        return when (expression) {
            is PsiParenthesizedExpression -> inferExpression(expression.expression, facts)
            is PsiTypeCastExpression -> inferExpression(expression.operand, facts)
            is PsiLiteralExpression -> {
                if (expression.value == null) JavaNullability.NULLABLE else JavaNullability.NONNULL
            }
            is PsiNewExpression -> JavaNullability.NONNULL
            is PsiThisExpression -> JavaNullability.NONNULL
            is PsiClassObjectAccessExpression -> JavaNullability.NONNULL
            is PsiConditionalExpression -> {
                val thenValue = inferExpression(expression.thenExpression, facts)
                val elseValue = inferExpression(expression.elseExpression, facts)
                if (thenValue == JavaNullability.NULLABLE || elseValue == JavaNullability.NULLABLE) {
                    JavaNullability.NULLABLE
                } else if (thenValue == JavaNullability.NONNULL && elseValue == JavaNullability.NONNULL) {
                    JavaNullability.NONNULL
                } else {
                    JavaNullability.UNKNOWN
                }
            }
            is PsiReferenceExpression -> {
                when (val resolved = safeResolve(expression)) {
                    is PsiField -> facts.fields[resolved] ?: JavaNullability.UNKNOWN
                    is PsiParameter -> facts.parameters[resolved] ?: JavaNullability.UNKNOWN
                    else -> JavaNullability.UNKNOWN
                }
            }
            is PsiMethodCallExpression -> {
                val method = safeResolve(expression) as? PsiMethod ?: return JavaNullability.UNKNOWN
                facts.methods[method] ?: JavaNullability.UNKNOWN
            }
            else -> {
                if (expression.type is PsiPrimitiveType) JavaNullability.NONNULL else JavaNullability.UNKNOWN
            }
        }
    }

    private fun combine(values: List<JavaNullability>): JavaNullability {
        if (values.isEmpty()) return JavaNullability.UNKNOWN
        if (values.any { it == JavaNullability.NULLABLE }) return JavaNullability.NULLABLE
        if (values.all { it == JavaNullability.NONNULL }) return JavaNullability.NONNULL
        return JavaNullability.UNKNOWN
    }

    private fun annotationNullability(owner: PsiModifierListOwner): JavaNullability? {
        annotationNullability(owner.annotations)?.let { return it }
        val type = when (owner) {
            is PsiMethod -> owner.returnType
            is PsiField -> owner.type
            is PsiParameter -> owner.type
            else -> null
        }
        return type?.let { annotationNullability(it.annotations) }
    }

    private fun annotationNullability(annotations: Array<PsiAnnotation>): JavaNullability? {
        var nonNull: JavaNullability? = null
        for (annotation in annotations) {
            val name = annotation.qualifiedName?.substringAfterLast('.') ?: continue
            when (name.lowercase()) {
                "nullable", "checkfornull", "nullallowed" -> return JavaNullability.NULLABLE
                "nonnull", "notnull" -> nonNull = JavaNullability.NONNULL
            }
        }
        return nonNull
    }

    private fun collectFieldAssignments(fields: Set<PsiField>): Map<PsiField, List<PsiAssignmentExpression>> {
        val result = HashMap<PsiField, MutableList<PsiAssignmentExpression>>()
        for (file in javaSourceFiles) {
            file.accept(object : JavaRecursiveElementVisitor() {
                override fun visitAssignmentExpression(expression: PsiAssignmentExpression) {
                    val field = (expression.lExpression as? PsiReferenceExpression)
                        ?.let { safeResolve(it) as? PsiField }
                    if (field != null && field in fields) {
                        result.getOrPut(field) { ArrayList() }.add(expression)
                    }
                    super.visitAssignmentExpression(expression)
                }
            })
        }
        return result
    }

    private fun collectReturns(method: PsiMethod): List<PsiReturnStatement> {
        val result = ArrayList<PsiReturnStatement>()
        method.body?.accept(object : JavaRecursiveElementVisitor() {
            override fun visitClass(aClass: PsiClass) = Unit
            override fun visitAnonymousClass(aClass: PsiAnonymousClass) = Unit
            override fun visitLambdaExpression(expression: PsiLambdaExpression) = Unit
            override fun visitReturnStatement(statement: PsiReturnStatement) {
                result.add(statement)
                super.visitReturnStatement(statement)
            }
        })
        return result
    }

    private fun hasNullCheck(method: PsiMethod, parameter: PsiParameter): Boolean {
        var found = false
        method.body?.accept(object : JavaRecursiveElementVisitor() {
            override fun visitClass(aClass: PsiClass) = Unit
            override fun visitAnonymousClass(aClass: PsiAnonymousClass) = Unit
            override fun visitLambdaExpression(expression: PsiLambdaExpression) = Unit
            override fun visitBinaryExpression(expression: com.intellij.psi.PsiBinaryExpression) {
                if (found) return
                val token = expression.operationTokenType
                if (token == JavaTokenType.EQEQ || token == JavaTokenType.NE) {
                    val left = expression.lOperand
                    val right = expression.rOperand
                    if ((isNullLiteral(left) && isParameterReference(right, parameter)) ||
                        (isNullLiteral(right) && isParameterReference(left, parameter))
                    ) {
                        found = true
                    }
                }
                super.visitBinaryExpression(expression)
            }
        })
        return found
    }

    private fun isDirectlyDereferenced(method: PsiMethod, parameter: PsiParameter): Boolean {
        var found = false
        method.body?.accept(object : JavaRecursiveElementVisitor() {
            override fun visitClass(aClass: PsiClass) = Unit
            override fun visitAnonymousClass(aClass: PsiAnonymousClass) = Unit
            override fun visitLambdaExpression(expression: PsiLambdaExpression) = Unit
            override fun visitReferenceExpression(expression: PsiReferenceExpression) {
                if (found) return
                if (safeResolve(expression) == parameter) {
                    val parent = expression.parent
                    if ((parent is PsiMethodCallExpression && parent.methodExpression == expression) ||
                        (parent is PsiReferenceExpression && parent.qualifierExpression == expression) ||
                        (parent is PsiArrayAccessExpression && parent.arrayExpression == expression)
                    ) {
                        found = true
                    }
                }
                super.visitReferenceExpression(expression)
            }
        })
        return found
    }

    private fun isNullLiteral(expression: PsiExpression?): Boolean {
        return expression is PsiLiteralExpression && expression.value == null
    }

    private fun isParameterReference(expression: PsiExpression?, parameter: PsiParameter): Boolean {
        return expression is PsiReferenceExpression && safeResolve(expression) == parameter
    }

    private fun safeResolve(expression: PsiExpression): Any? {
        return try {
            when (expression) {
                is PsiReferenceExpression -> expression.resolve()
                is PsiMethodCallExpression -> expression.resolveMethod()
                else -> null
            }
        } catch (_: RuntimeException) {
            null
        }
    }
}
