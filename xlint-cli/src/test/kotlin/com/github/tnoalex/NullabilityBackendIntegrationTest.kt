package com.github.tnoalex

import com.github.tnoalex.issues.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyIssue
import com.github.tnoalex.issues.kotlin.withJava.NullablePassedToPlatformParamIssue
import com.github.tnoalex.issues.kotlin.withJava.PlatformArgumentPassedToNonNullKotlinParamIssue
import com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformExpressionUsageIssue
import com.github.tnoalex.issues.kotlin.withJava.nonnullAssertion.NonNullAssertionOnNullableTypeIssue
import com.github.tnoalex.issues.kotlin.withJava.nonnullAssertion.NonNullAssertionOnPlatformTypeIssue
import com.github.tnoalex.processor.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyProcessor
import com.github.tnoalex.processor.kotlin.withJava.PlatformArgumentToNonNullKotlinParameterProcessor
import com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.JavaNullabilityModel
import io.github.xyzboom.xlint.analysis.JavaNullabilityScope
import io.github.xyzboom.xlint.analysis.NullabilityBackend
import io.github.xyzboom.xlint.analysis.NullabilityBackendRegistry
import io.github.xyzboom.xlint.analysis.ScopedNullabilityBackend
import io.github.xyzboom.xlint.analysis.SourceNullabilityBackend
import io.github.xyzboom.xlint.analysis.nullabilityOf
import io.github.xyzboom.xlint.analysis.Subject
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.util.PsiTreeUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NullabilityBackendIntegrationTest {
    private class StubBackend(
        private val answers: Map<Pair<Subject, Element>, JavaNullability>,
    ) : NullabilityBackend {
        override fun snapshot(): JavaNullabilityModel = JavaNullabilityModel.EMPTY

        override fun query(subject: Subject, element: Element): JavaNullability {
            return answers[subject to element] ?: JavaNullability.UNKNOWN
        }
    }

    private class ConstantBackend(
        private val answer: JavaNullability,
    ) : NullabilityBackend {
        override fun snapshot(): JavaNullabilityModel = JavaNullabilityModel.EMPTY
        override fun query(subject: Subject, element: Element): JavaNullability = answer
    }

    @Test
    fun nonNullReturnAnswerPropagatesThroughKotlinInitializers() {
        val method = Subject.JavaMethod(
            owner = "initializerNullability/JavaProvider",
            name = "value",
            descriptor = "()Ljava/lang/String;",
        )
        val backend = StubBackend(mapOf((method to Element.Return) to JavaNullability.NONNULL))
        runWithCompilerEnv("resources@initializerNullability", backend) { env ->
            val processor = UncertainNullablePlatformTypeProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            assertTrue(collectIssues<UncertainNullablePlatformExpressionUsageIssue>(this).isEmpty())
            assertTrue(
                collectIssues<com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformCallerIssue>(this)
                    .isEmpty()
            )
            assertTrue(
                collectIssues<com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformTypeInPropertyIssue>(this)
                    .isEmpty()
            )
        }
    }

    @Test
    fun nullableAndMutableInitializersDoNotInheritNonNullFacts() {
        val method = Subject.JavaMethod(
            owner = "initializerNullabilityNegative/JavaProvider",
            name = "value",
            descriptor = "()Ljava/lang/String;",
        )
        val backend = StubBackend(mapOf((method to Element.Return) to JavaNullability.NONNULL))
        runWithCompilerEnv("resources@initializerNullabilityNegative", backend) { env ->
            confidenceLevel = com.github.tnoalex.issues.ConfidenceLevel.EXTREMELY_LOW
            val processor = UncertainNullablePlatformTypeProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            val assertions = collectIssues<NonNullAssertionOnNullableTypeIssue>(this)
            assertEquals(2, assertions.size)
            assertTrue(assertions.any { it.content?.contains("nullable!!") == true })
            assertTrue(assertions.any { it.content?.contains("mutable!!") == true })
            val platformAssertions = collectIssues<NonNullAssertionOnPlatformTypeIssue>(this)
            assertTrue(platformAssertions.any { it.content?.contains("mutablePlatform!!") == true })
        }
    }

    @Test
    fun nullableParameterAnswerSuppressesNullablePassedToPlatformParamIssue() {
        val method = Subject.JavaMethod(owner = "A", name = "func1", descriptor = "(LA;)V")
        val backend = StubBackend(mapOf((method to Element.Parameter(0)) to JavaNullability.NULLABLE))

        runWithCompilerEnv("resources@nullablePassedToPlatformTypeParam", backend) { env ->
            val processor = UncertainNullablePlatformTypeProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            val issues = collectIssues<NullablePassedToPlatformParamIssue>(this)
            assertEquals(1, issues.size)
            assertEquals("func2", issues.single().calledFunctionName)
        }
    }

    @Test
    fun nonNullReturnAnswerMatchesGenericMethodErasedBound() {
        val method = Subject.JavaMethod(
            owner = "genericMethodPlatformType/java/GenericHolder",
            name = "value",
            descriptor = "()Ljava/lang/CharSequence;",
        )
        val backend = StubBackend(mapOf((method to Element.Return) to JavaNullability.NONNULL))

        runWithCompilerEnv("resources@genericMethodPlatformType", backend) { env ->
            val processor = UncertainNullablePlatformTypeProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            val issues = collectIssues<UncertainNullablePlatformExpressionUsageIssue>(this)
            assertTrue(issues.isEmpty())
        }
    }

    @Test
    fun nonNullReturnAnswerSuppressesPlatformExpressionIssue() {
        val method = Subject.JavaMethod(
            owner = "unclearPlatformType/java/JavaLibSample0",
            name = "funcInJava0",
            descriptor = "()Ljava/lang/String;",
        )
        val backend = StubBackend(mapOf((method to Element.Return) to JavaNullability.NONNULL))

        runWithCompilerEnv("resources@unclearPlatformType", backend) { env ->
            val processor = UncertainNullablePlatformTypeProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            val issues = collectIssues<UncertainNullablePlatformExpressionUsageIssue>(this)
            assertEquals(1, issues.size)
            assertFalse(issues.any { it.startLine == 22 })
        }
    }

    @Test
    fun nonNullGetterAnswerSuppressesJavaGetterPlatformUsageIssue() {
        val method = Subject.JavaMethod(
            owner = "javaGetterPlatformUsage/GetterBean",
            name = "getText",
            descriptor = "()Ljava/lang/String;",
        )
        val backend = StubBackend(mapOf((method to Element.Return) to JavaNullability.NONNULL))

        runWithCompilerEnv("resources@javaGetterPlatformUsage", backend) { env ->
            val processor = UncertainNullablePlatformTypeProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            val issues = collectIssues<UncertainNullablePlatformExpressionUsageIssue>(this)
            assertEquals(setOf(10, 24), issues.map { it.startLine }.toSet())
        }
    }

    @Test
    fun nonNullFieldAnswerSuppressesJavaFieldPlatformUsageIssue() {
        val field = Subject.JavaField(
            owner = "javaFieldPlatformUsage/FieldBean",
            name = "text",
            descriptor = "Ljava/lang/String;",
        )
        val backend = StubBackend(mapOf((field to Element.Field) to JavaNullability.NONNULL))

        runWithCompilerEnv("resources@javaFieldPlatformUsage", backend) { env ->
            val processor = UncertainNullablePlatformTypeProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            val issues = collectIssues<UncertainNullablePlatformExpressionUsageIssue>(this)
            assertTrue(issues.isEmpty())
        }
    }

    @Test
    fun nonNullReturnAnswerSuppressesNonNullAssertionOnPlatformType() {
        val method = Subject.JavaMethod(owner = "A", name = "func", descriptor = "()LA;")
        val backend = StubBackend(mapOf((method to Element.Return) to JavaNullability.NONNULL))

        runWithCompilerEnv("resources@nonnullAssertionOnPlatformType", backend) { env ->
            val processor = UncertainNullablePlatformTypeProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            assertTrue(collectIssues<NonNullAssertionOnPlatformTypeIssue>(this).isEmpty())
        }
    }

    @Test
    fun nullableReturnAnswerReportsNonNullAssertionOnNullableType() {
        val method = Subject.JavaMethod(owner = "A", name = "func", descriptor = "()LA;")
        val backend = StubBackend(mapOf((method to Element.Return) to JavaNullability.NULLABLE))

        runWithCompilerEnv("resources@nonnullAssertionOnPlatformType", backend) { env ->
            confidenceLevel = com.github.tnoalex.issues.ConfidenceLevel.EXTREMELY_LOW
            val processor = UncertainNullablePlatformTypeProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            assertTrue(collectIssues<NonNullAssertionOnPlatformTypeIssue>(this).isEmpty())
            val issues = collectIssues<NonNullAssertionOnNullableTypeIssue>(this)
            assertEquals(1, issues.size)
            assertEquals(2, issues.single().startLine)
        }
    }

    @Test
    fun nonNullParameterAnswerSuppressesPlatformArgumentIssue() {
        val method = Subject.JavaMethod(
            owner = "platformArgumentToKotlin/JavaCaller",
            name = "call",
            descriptor = "(Ljava/lang/String;)V",
        )
        val backend = StubBackend(mapOf((method to Element.Parameter(0)) to JavaNullability.NONNULL))

        runWithCompilerEnv("resources@platformArgumentToKotlin", backend) { env ->
            val processor = PlatformArgumentToNonNullKotlinParameterProcessor()
            runProcessorOnAllJavaFiles(env, this, processor)
            assertTrue(collectIssues<PlatformArgumentPassedToNonNullKotlinParamIssue>(this).isEmpty())
        }
    }

    @Test
    fun nonNullInheritedJavaFactsSuppressKotlinInheritIssues() {
        val method = Subject.JavaMethod(
            owner = "kotlinInheritNullability/JavaBase",
            name = "platformParam",
            descriptor = "(Ljava/lang/String;)V",
        )
        val returnMethod = Subject.JavaMethod(
            owner = "kotlinInheritNullability/JavaBase",
            name = "platformReturn",
            descriptor = "()Ljava/lang/String;",
        )
        val backend = StubBackend(
            mapOf(
                (method to Element.Parameter(0)) to JavaNullability.NONNULL,
                (method to Element.Return) to JavaNullability.UNKNOWN,
                (returnMethod to Element.Return) to JavaNullability.NONNULL,
            )
        )

        runWithCompilerEnv("resources@kotlinInheritNullability", backend) { env ->
            val processor = KotlinInheritJavaNullabilityInconsistencyProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            assertTrue(collectIssues<KotlinInheritJavaNullabilityInconsistencyIssue>(this).isEmpty())
        }
    }

    @Test
    fun nullableInheritedJavaParameterReportsKotlinInheritIssue() {
        val method = Subject.JavaMethod(
            owner = "kotlinInheritNullability/JavaBase",
            name = "platformParam",
            descriptor = "(Ljava/lang/String;)V",
        )
        val returnMethod = Subject.JavaMethod(
            owner = "kotlinInheritNullability/JavaBase",
            name = "platformReturn",
            descriptor = "()Ljava/lang/String;",
        )
        val backend = StubBackend(
            mapOf(
                (method to Element.Parameter(0)) to JavaNullability.NULLABLE,
                (returnMethod to Element.Return) to JavaNullability.NONNULL,
            )
        )

        runWithCompilerEnv("resources@kotlinInheritNullability", backend) { env ->
            val processor = KotlinInheritJavaNullabilityInconsistencyProcessor()
            runProcessorOnAllKtFiles(env, this, processor)
            val issues = collectIssues<KotlinInheritJavaNullabilityInconsistencyIssue>(this)
            assertEquals(1, issues.size)
            assertEquals(0, issues.single().parameterIndex)
            assertFalse(issues.single().returnTypeInconsistent)
        }
    }

    @Test
    fun sourceBackendInfersConservativeJavaNullability() {
        runWithCompilerEnv("resources@sourceNullability") { env ->
            val backend = SourceNullabilityBackend(env)
            val method = { name: String, descriptor: String ->
                Subject.JavaMethod(owner = "sourceNullability/Sample", name = name, descriptor = descriptor)
            }

            assertEquals(
                JavaNullability.NULLABLE,
                backend.query(method("nullableReturn", "()Ljava/lang/String;"), Element.Return)
            )
            assertEquals(
                JavaNullability.NONNULL,
                backend.query(method("nonNullReturn", "()Ljava/lang/String;"), Element.Return)
            )
            assertEquals(
                JavaNullability.UNKNOWN,
                backend.query(method("unknownReturn", "(Ljava/lang/String;)Ljava/lang/String;"), Element.Return)
            )
            assertEquals(
                JavaNullability.NONNULL,
                backend.query(method("getField", "()Ljava/lang/String;"), Element.Return)
            )
            assertEquals(
                JavaNullability.NULLABLE,
                backend.query(method("getNullableField", "()Ljava/lang/String;"), Element.Return)
            )
            assertEquals(
                JavaNullability.NONNULL,
                backend.query(method("useParam", "(Ljava/lang/String;)V"), Element.Parameter(0))
            )
            assertEquals(
                JavaNullability.NULLABLE,
                backend.query(method("checkParam", "(Ljava/lang/String;)V"), Element.Parameter(0))
            )
            assertEquals(
                JavaNullability.NONNULL,
                backend.query(Subject.JavaField("sourceNullability/Sample", "field", "Ljava/lang/String;"), Element.Field)
            )
            assertEquals(
                JavaNullability.NULLABLE,
                backend.query(Subject.JavaField("sourceNullability/Sample", "nullableField", "Ljava/lang/String;"), Element.Field)
            )

            val registryBackend = NullabilityBackendRegistry.default().create("source", environment = env)
            assertEquals(
                JavaNullability.NULLABLE,
                registryBackend.query(method("nullableReturn", "()Ljava/lang/String;"), Element.Return)
            )

            val sampleClass = env.javaSourceFiles.single().classes.single()
            val psiMethod = sampleClass.findMethodsByName("nonNullReturn", false).single()
            val ruleContext = XLintContext(session, nullabilityBackend = backend)
            assertEquals(JavaNullability.NONNULL, ruleContext.nullabilityOf(psiMethod))
        }
    }

    @Test
    fun scopedBackendRoutesByDeclarationOrigin() {
        runWithCompilerEnv("resources@sourceNullability") { env ->
            val scopedBackend = ScopedNullabilityBackend(
                defaultBackend = ConstantBackend(JavaNullability.UNKNOWN),
                scopedBackends = mapOf(
                    JavaNullabilityScope.SOURCE to ConstantBackend(JavaNullability.NULLABLE),
                    JavaNullabilityScope.JAR to ConstantBackend(JavaNullability.NONNULL),
                )
            )
            val context = XLintContext(session, nullabilityBackend = scopedBackend)

            val sampleClass = env.javaSourceFiles.single().classes.single()
            val sourceMethod = sampleClass.findMethodsByName("nonNullReturn", false).single()
            assertEquals(JavaNullability.NULLABLE, context.nullabilityOf(sourceMethod))

            val compiledMethod = PsiTreeUtil.findChildrenOfType(
                env.javaSourceFiles.single(),
                PsiMethodCallExpression::class.java
            ).firstNotNullOfOrNull { it.resolveMethod() }
                ?: error("Expected a resolvable Java method call in fixture")
            assertEquals(JavaNullability.NONNULL, context.nullabilityOf(compiledMethod))
        }
    }

    @Test
    fun unconfiguredScopeFallsBackToGlobalBackend() {
        runWithCompilerEnv("resources@sourceNullability") { env ->
            val scopedBackend = ScopedNullabilityBackend(
                defaultBackend = ConstantBackend(JavaNullability.NULLABLE),
                scopedBackends = mapOf(
                    JavaNullabilityScope.JAR to ConstantBackend(JavaNullability.NONNULL),
                )
            )
            val context = XLintContext(session, nullabilityBackend = scopedBackend)
            val sampleClass = env.javaSourceFiles.single().classes.single()
            val sourceMethod = sampleClass.findMethodsByName("nonNullReturn", false).single()
            assertEquals(JavaNullability.NULLABLE, context.nullabilityOf(sourceMethod))
        }
    }
}
