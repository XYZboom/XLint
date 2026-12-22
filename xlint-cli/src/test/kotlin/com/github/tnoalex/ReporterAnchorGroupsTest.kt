package com.github.tnoalex

import com.github.tnoalex.formatter.FormatterTypeEnum
import com.github.tnoalex.formatter.Reporter
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.Issue
import com.github.tnoalex.issues.IssueAnchor
import com.github.tnoalex.issues.IssueAnchorKind
import com.github.tnoalex.issues.kotlin.withJava.NullablePassedToPlatformParamIssue
import com.github.tnoalex.specs.FormatterSpec
import com.github.tnoalex.statistics.Statistics
import com.google.gson.JsonParser
import io.github.xyzboom.xlint.IContext
import org.jetbrains.kotlin.analysis.api.KaSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ReporterAnchorGroupsTest {
    @TempDir
    lateinit var tempDir: Path

    private val anchor = IssueAnchor(
        language = "java",
        owner = "com.example.Foo",
        kind = IssueAnchorKind.METHOD,
        name = "foo",
        descriptor = "(Ljava/lang/String;)V",
    )

    private fun issue(file: String, parameterIndex: Int, line: Int) =
        NullablePassedToPlatformParamIssue(
            affectedFile = file,
            content = "foo(value)",
            startPosition = line to 1,
            calledFunctionFile = "Foo.java",
            calledFunctionName = "foo",
            calledFunctionStartLine = 10,
            parameterIndex = parameterIndex,
            anchor = anchor,
        )

    @Test
    fun reportContainsAnchorGroupsWithoutChangingIssueList() {
        val issues = linkedSetOf(
            issue("/repo/a/Usage.kt", 0, 10),
            issue("/repo/b/Usage.kt", 1, 20),
        )
        val spec = FormatterSpec(
            srcPathPrefix = "/repo",
            resultOutPath = tempDir,
            resultOutPrefix = "report",
            resultFormat = FormatterTypeEnum.JSON,
        )

        Reporter(spec, FakeContext(issues)).report()

        val reportFile = Files.list(tempDir).use { paths ->
            paths.filter { it.fileName.toString().endsWith(".json") }.findFirst().orElseThrow()
        }
        val report = JsonParser.parseString(Files.readString(reportFile)).asJsonObject

        val issueLists = report.getAsJsonObject("Issues").entrySet()
        val issueCount = issueLists.sumOf { it.value.asJsonArray.size() }
        assertEquals(issues.size, issueCount)

        val groups = report.getAsJsonArray("AnchorGroups")
        assertEquals(1, groups.size())
        val group = groups[0].asJsonObject
        assertEquals(2, group["issueCount"].asInt)
        assertEquals("foo", group.getAsJsonObject("anchor")["name"].asString)
        assertEquals(2, group.getAsJsonArray("issues").size())
        val stats = report.getAsJsonObject("Statistics").getAsJsonObject("AnchorStatistics")
        assertEquals(1, stats["AnchorCount"].asInt)
        assertEquals(2, stats["AnchoredIssueCount"].asInt)
        assertEquals(0, stats["UnanchoredIssueCount"].asInt)
    }

    private class FakeContext(override val issues: Set<Issue>) : IContext {
        override var session: KaSession
            get() = error("session is not used by Reporter")
            set(_) {}

        override val stats: List<Statistics> = emptyList()
        override var confidenceLevel: ConfidenceLevel = ConfidenceLevel.DEFAULT
        override fun reportIssue(issue: Issue) {}
        override fun reportIssues(issue: List<Issue>) {}
        override fun resetContext() {}
        override fun reportStatistics(statistics: Statistics) {}
    }
}
