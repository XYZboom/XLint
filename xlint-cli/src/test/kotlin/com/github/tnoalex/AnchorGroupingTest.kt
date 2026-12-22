package com.github.tnoalex

import com.github.tnoalex.formatter.AnchorGrouping
import com.github.tnoalex.formatter.FormatterTypeEnum
import com.github.tnoalex.issues.IssueAnchor
import com.github.tnoalex.issues.IssueAnchorKind
import com.github.tnoalex.issues.kotlin.withJava.NullablePassedToPlatformParamIssue
import com.github.tnoalex.specs.FormatterSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class AnchorGroupingTest {
    private val spec = FormatterSpec(
        srcPathPrefix = "/repo",
        resultOutPath = Path.of("/repo/xlint-report.json"),
        resultOutPrefix = "xlint-report",
        resultFormat = FormatterTypeEnum.JSON,
    )

    private val fooString = IssueAnchor(
        language = "java",
        owner = "com.example.Foo",
        kind = IssueAnchorKind.METHOD,
        name = "foo",
        descriptor = "(Ljava/lang/String;)V",
    )

    private val fooInt = fooString.copy(descriptor = "(I)V")

    private fun issue(
        file: String,
        parameterIndex: Int,
        anchor: IssueAnchor?,
        startLine: Int = 1,
    ) = NullablePassedToPlatformParamIssue(
        affectedFile = file,
        content = "foo(value)",
        startPosition = startLine to 1,
        calledFunctionFile = "Foo.java",
        calledFunctionName = "foo",
        calledFunctionStartLine = 10,
        parameterIndex = parameterIndex,
        anchor = anchor,
    )

    @Test
    fun groupsSameMethodAcrossParametersAndFilesWhileKeepingDetails() {
        val issues = listOf(
            issue("/repo/b/Usage.kt", parameterIndex = 1, anchor = fooString, startLine = 20),
            issue("/repo/a/Usage.kt", parameterIndex = 0, anchor = fooString, startLine = 10),
            issue("/repo/c/Usage.kt", parameterIndex = 0, anchor = fooInt, startLine = 30),
        )

        val groups = AnchorGrouping.group(issues, spec)

        assertEquals(2, groups.size)
        @Suppress("UNCHECKED_CAST")
        val first = groups.single {
            (it["anchor"] as Map<String, Any>)["descriptor"] == "(Ljava/lang/String;)V"
        }
        assertEquals(2, first["issueCount"])
        @Suppress("UNCHECKED_CAST")
        val firstAnchor = first["anchor"] as Map<String, Any>
        assertEquals("foo", firstAnchor["name"])
        @Suppress("UNCHECKED_CAST")
        val details = first["issues"] as List<Map<String, Any>>
        assertEquals(listOf("/a/Usage.kt", "/b/Usage.kt"), details.map { (it["affectedFiles"] as List<*>).single() })
        assertEquals(listOf(0, 1), details.map { (it["parameterIndex"] as Number).toInt() })
        assertTrue(details.all { it["anchorRole"] == "parameter" })

        @Suppress("UNCHECKED_CAST")
        val second = groups.single {
            (it["anchor"] as Map<String, Any>)["descriptor"] == "(I)V"
        }
        assertEquals(1, second["issueCount"])
    }

    @Test
    fun unwrapExposesAnchorAndOmitsItForUnanchoredIssues() {
        val anchored = issue("/repo/a/Usage.kt", 0, fooString)
        val raw = anchored.unwrap(spec)
        @Suppress("UNCHECKED_CAST")
        val anchor = raw["anchor"] as Map<String, Any>
        assertEquals("java", anchor["language"])
        assertEquals("com.example.Foo", anchor["owner"])
        assertEquals("method", anchor["kind"])
        assertEquals("foo", anchor["name"])
        assertEquals("(Ljava/lang/String;)V", anchor["descriptor"])

        val unanchored = issue("/repo/a/Usage.kt", 0, null)
        assertNull(unanchored.unwrap(spec)["anchor"])
        assertEquals(0, AnchorGrouping.group(listOf(unanchored), spec).size)
    }

    @Test
    fun groupingIsDeterministic() {
        val issues = listOf(
            issue("/repo/b/Usage.kt", 1, fooString, startLine = 20),
            issue("/repo/a/Usage.kt", 0, fooString, startLine = 10),
            issue("/repo/c/Usage.kt", 0, fooInt, startLine = 30),
        )
        val forward = AnchorGrouping.group(issues, spec)
        val reverse = AnchorGrouping.group(issues.reversed(), spec)

        assertEquals(forward.toString(), reverse.toString())
        assertNotNull(forward[0]["anchor"])
    }
}
