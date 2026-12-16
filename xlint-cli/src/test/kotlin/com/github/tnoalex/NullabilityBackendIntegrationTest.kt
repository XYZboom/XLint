package com.github.tnoalex

import com.github.tnoalex.issues.kotlin.withJava.NullablePassedToPlatformParamIssue
import com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformExpressionUsageIssue
import com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor
import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.JavaNullabilityModel
import io.github.xyzboom.xlint.analysis.NullabilityBackend
import io.github.xyzboom.xlint.analysis.Subject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
}
