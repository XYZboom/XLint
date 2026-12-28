package com.github.tnoalex

import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyIssue
import com.github.tnoalex.processor.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyProcessor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NestedOverrideTest {
    companion object {
        private val issues by lazy {
            var result = emptyList<KotlinInheritJavaNullabilityInconsistencyIssue>()
            runWithCompilerEnv("resources@s9Nested") { env ->
                runProcessorOnAllKtFiles(env, this, KotlinInheritJavaNullabilityInconsistencyProcessor())
                result = collectIssues(this)
            }
            result
        }
    }

    private fun reports(name: String) = issues.filter { it.functionName == name }

    @Test
    fun nonNullContainersDoNotHideNestedPositions() {
        val issue = reports("deep").single()
        assertEquals(0, issue.parameterIndex)
        assertEquals("parameter", issue.anchorRole)
        assertEquals("parameter[0][1][0] NULLABLE -> NONNULL", issue.content)
        assertEquals(ConfidenceLevel.HIGH, issue.confidenceLevel)
    }

    @Test
    fun compatibleArgumentsAreSafe() {
        assertTrue(reports("compatible").isEmpty())
    }

    @Test
    fun platformInnerAndOuterContractsAreSeparate() {
        val inner = reports("platform").single()
        assertEquals("parameter[0][0] UNKNOWN -> NONNULL", inner.content)
        assertEquals(ConfidenceLevel.LOW, inner.confidenceLevel)
        assertNull(reports("platformOuterOnly").single().content)
    }

    @Test
    fun returnArgumentsRespectProjectionsAndDeclarationSiteVariance() {
        for (name in listOf("result", "sink", "invariant", "consumer")) {
            val issue = reports(name).single()
            assertTrue(issue.returnTypeInconsistent, name)
            assertTrue("[0]" in issue.content.orEmpty(), name)
        }
        for (name in listOf("safeResult", "safeSink", "safeProducer")) {
            assertTrue(reports(name).isEmpty(), name)
        }
    }

    @Test
    fun returnSubstitutionCanIntroduceNestedArguments() {
        val result = reports("wrapped").single()
        assertTrue(result.returnTypeInconsistent)
        assertEquals("return[0] NONNULL -> NULLABLE", result.content)
    }

    @Test
    fun substitutedLoaderAndDataAreReportedSeparately() {
        val pair = reports("onLoadFinished").sortedBy { it.parameterIndex }
        assertEquals(listOf(0, 1), pair.map { it.parameterIndex })
        assertEquals("parameter[0][0] NULLABLE -> NONNULL", pair.first().content)
        assertNotNull(pair.first().anchor)
        assertEquals(pair.first().anchor, pair.last().anchor)
        assertNull(pair.last().content)
    }
}
