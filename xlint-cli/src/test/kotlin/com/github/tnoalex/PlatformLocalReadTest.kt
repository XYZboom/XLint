package com.github.tnoalex

import com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformExpressionUsageIssue
import com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlatformLocalReadTest {
    @Test
    fun reportsOnlyPlatformValuesRequiredToBeNonNullAtTheUseSite() {
        runWithCompilerEnv("resources@platformLocalRead") { env ->
            runProcessorOnAllKtFiles(env, this, UncertainNullablePlatformTypeProcessor())
            val issues = collectIssues<UncertainNullablePlatformExpressionUsageIssue>(this)
            // Inferred initializers and assignments to platform variables have no non-null requirement.
            assertEquals(
                listOf(
                    7 to "v", 11 to "JavaApi.get()", 27 to "v",
                    38 to "v", 39 to "v", 40 to "v"
                ),
                issues.sortedBy { it.startLine }.map { it.startLine to it.content }
            )
        }
    }
}
