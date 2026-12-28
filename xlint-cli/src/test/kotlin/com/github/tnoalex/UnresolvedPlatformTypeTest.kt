package com.github.tnoalex

import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.kotlin.withJava.UncertainNullablePlatformCallerIssue
import com.github.tnoalex.processor.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyProcessor
import com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class UnresolvedPlatformTypeTest {
    @TempDir
    lateinit var root: File

    private fun checkReceivers(java: String, kotlin: String, vararg expected: String, suppressed: Int = 0) {
        root.resolve("Api.java").writeText(java)
        root.resolve("Use.kt").writeText(kotlin)
        runWithCompilerEnv("file@${root.absolutePath}") { env ->
            confidenceLevel = ConfidenceLevel.LOW
            runProcessorOnAllKtFiles(env, this, UncertainNullablePlatformTypeProcessor())
            val calls = collectIssues<UncertainNullablePlatformCallerIssue>(this)
            assertEquals(expected.toList(), calls.map { it.caller }.sorted())
            assertEquals(suppressed, suppressedUnresolvedTypes)
            resetContext()
            assertEquals(0, suppressedUnresolvedTypes)
        }
    }

    @Test
    fun unresolvedOverridesAndPlatformUsesAreNotReported() {
        root.resolve("Api.java").writeText("""
            class Api {
                static java.util.List<Missing> items;
                void load(java.util.List<Missing> values) {}
            }
        """.trimIndent())
        root.resolve("Use.kt").writeText("""
            class Use : Api() {
                override fun load(values: List<Missing>) {}
            }
            val items = Api.items
            fun use() { Api.items!! }
        """.trimIndent())
        runWithCompilerEnv("file@${root.absolutePath}") { env ->
            runProcessorOnAllKtFiles(env, this, KotlinInheritJavaNullabilityInconsistencyProcessor())
            runProcessorOnAllKtFiles(env, this, UncertainNullablePlatformTypeProcessor())
            assertEquals(0, issues.size, issues.toString())
        }
    }

    @Test
    fun missingBindingReceiver() {
        checkReceivers("class Api { static Binding binding; }", "fun use() = Api.binding.foo", suppressed = 1)
    }

    @Test
    fun stubWithNullableField() {
        root.resolve("Nullable.java").writeText("package org.jetbrains.annotations; public @interface Nullable {}")
        root.resolve("Binding.java").writeText("class Binding { @org.jetbrains.annotations.Nullable String foo; }")
        // The binding is platform-typed and the stub makes foo explicitly nullable.
        checkReceivers(
            "class Api { static Binding binding; }", "fun use() = Api.binding.foo.length",
            "Api.binding", "Api.binding.foo"
        )
    }

    @Test
    fun resolvedJavaReceiver() {
        checkReceivers("class Api { static String text; }", "fun use() = Api.text.length", "Api.text")
    }

    @Test
    fun unresolvedNestedArgument() {
        checkReceivers(
            "class Api { static java.util.Map<String, java.util.List<Missing>> items; }",
            "fun use() = Api.items.size", suppressed = 1
        )
    }

    @Test
    fun distinctSitesOnOneLineAreCountedSeparately() {
        checkReceivers(
            "class Api { static Binding binding; }",
            "fun use() { Api.binding.foo; Api.binding.bar }", suppressed = 2
        )
    }

    @Test
    fun unresolvedKotlinReceiver() {
        checkReceivers("class Api {}", "fun use(binding: MissingBinding) = binding.foo", suppressed = 1)
    }

    @Test
    fun resolvedGenericAndStarProjection() {
        checkReceivers(
            "class Api { static java.util.List<?> items; }",
            "fun use() = Api.items.size", "Api.items"
        )
    }
}
