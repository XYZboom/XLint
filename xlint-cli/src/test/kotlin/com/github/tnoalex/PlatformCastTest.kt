package com.github.tnoalex

import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformExpressionUsageIssue
import com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlatformCastTest {
    @Test
    fun reportsOnlyPlatformOperandsCastToNonNullTargets() {
        runWithCompilerEnv("resources@platformCast") { env ->
            confidenceLevel = ConfidenceLevel.LOW
            runProcessorOnAllKtFiles(env, this, UncertainNullablePlatformTypeProcessor())
            val issues = collectIssues<UncertainNullablePlatformExpressionUsageIssue>(this).sortedBy { it.startLine }
            assertEquals(
                listOf(
                    "JavaApi.comp() as Recycler",
                    "(JavaApi.comp()) as Recycler",
                    "JavaApi.list() as List<String>",
                    "it.tag as MealLink",
                    "api.getSystemService(\"credential\") as CredentialManager"
                ),
                issues.map { it.content }
            )
            assertEquals(listOf("comp", "comp", "list", "getTag", "getSystemService"), issues.map { it.anchor?.name })
            issues.forEach {
                assertEquals("expression", it.anchorRole)
                assertEquals(ConfidenceLevel.LOW, it.confidenceLevel)
            }
            assertEquals("Recycler", issues[1].expectType)
        }
    }
}
