package com.github.tnoalex

import com.github.tnoalex.issues.kotlin.withJava.ProvideImmutableCollectionIssue
import com.github.tnoalex.parser.StandaloneCompilerEnvironmentContext
import com.github.tnoalex.processor.kotlin.withJava.ProvideImmutableCollectionProcessor
import com.github.tnoalex.specs.KotlinCompilerSpec
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.util.PsiTreeUtil
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.skeleton.KotlinDeclarationSkeletonGenerator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class S7JavaCallTest {
    @TempDir
    lateinit var root: Path

    private fun scan(members: String, calls: String): List<ProvideImmutableCollectionIssue> {
        val src = root.resolve("src").createDirectories()
        src.resolve("Provider.kt").writeText("package sample\nclass Provider { $members }")
        src.resolve("Caller.java").writeText("""
            package sample;
            class Caller {
                void use(Provider obj) {
                    $calls
                }
            }
        """.trimIndent())
        val spec = KotlinCompilerSpec(
            src, emptyList(), Path.of(System.getProperty("java.home")),
            kotlinStdLibPath = Path.of(Unit::class.java.protectionDomain.codeSource.location.toURI()),
            disableCompilerLog = true,
        )
        val skeleton = KotlinDeclarationSkeletonGenerator.generate(spec, root.resolve("skeleton.jar"))
        lateinit var results: List<ProvideImmutableCollectionIssue>
        StandaloneCompilerEnvironmentContext(spec, javaKotlinStubJar = skeleton.outputJar).use { env ->
            val file = env.javaSourceFiles.single()
            env.runJavaAnalyze {
                val targets = PsiTreeUtil.findChildrenOfType(file, PsiMethodCallExpression::class.java)
                    .filter { it.methodExpression.qualifierExpression?.text == "obj" }
                assertTrue(targets.isNotEmpty())
                for (call in targets) {
                    // Compiled PSI implementations are runtime-only in KAA 2.5.
                    assertEquals("ClsMethodImpl", call.methodExpression.resolve()?.javaClass?.simpleName, call.text)
                }
                val context = XLintContext(this, kotlinSkeleton = skeleton)
                with(context) { ProvideImmutableCollectionProcessor().process(file) }
                results = collectIssues(context)
            }
        }
        return results
    }

    @Test
    fun readOnlyListIsReportedAtTheJavaInvocation() {
        val issue = scan("fun names(): List<String> = listOf()", """obj.names().set(0, "x");""").single()
        assertEquals("obj.names()", issue.content)
        assertEquals("sample.Provider.names", issue.providerKtElementFqName)
        assertEquals("sample.Caller", issue.useJavaClassFqName)
        assertEquals(4, issue.startLine)
        assertEquals(setOf("Provider.kt", "Caller.java"), issue.affectedFiles.map { Path.of(it).fileName.toString() }.toSet())
    }

    @Test
    fun mutableListIsExcluded() {
        assertTrue(scan("fun names(): MutableList<String> = mutableListOf()", """obj.names().set(0, "x");""").isEmpty())
    }

    @Test
    fun propertyGetterPreservesTheKotlinName() {
        val issue = scan("val items: Set<Int> = setOf()", "obj.getItems();").single()
        assertEquals("sample.Provider.items", issue.providerKtElementFqName)
        assertEquals("obj.getItems()", issue.content)
    }

    @Test
    fun compiledOverloadsUseTheOutermostKotlinType() {
        val issues = scan("""
            fun values(i: Int): Map<Int, String> = emptyMap()
            fun values(s: String): MutableMap<Int, List<String>> = mutableMapOf()
        """, """obj.values(0); obj.values("x");""")
        assertEquals(listOf("obj.values(0)"), issues.map { it.content })
    }
}
