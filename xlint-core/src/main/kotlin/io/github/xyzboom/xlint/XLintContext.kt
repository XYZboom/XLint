package io.github.xyzboom.xlint

import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.Issue
import com.github.tnoalex.statistics.Statistics
import io.github.xyzboom.xlint.analysis.DefaultNullabilityQueryService
import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.JavaNullabilityModel
import io.github.xyzboom.xlint.analysis.JavaNullabilityScope
import io.github.xyzboom.xlint.analysis.NullabilityBackend
import io.github.xyzboom.xlint.analysis.NullabilityQueryClient
import io.github.xyzboom.xlint.analysis.Subject
import org.jetbrains.kotlin.analysis.api.KaSession

class XLintContext(
    override var session: KaSession,
    override var confidenceLevel: ConfidenceLevel = ConfidenceLevel.DEFAULT,
    val nullabilityBackend: NullabilityBackend =
        NullabilityQueryClient(DefaultNullabilityQueryService()),
) : IContext {
    override val issues = HashSet<Issue>()
    override val stats = ArrayList<Statistics>()

    val javaNullability: JavaNullabilityModel by lazy {
        nullabilityBackend.snapshot()
    }

    inline fun <R> analyze(action: KaSession.() -> R): R {
        return session.action()
    }

    fun queryNullability(subject: Subject, element: Element): JavaNullability {
        return nullabilityBackend.query(subject, element)
    }

    fun queryNullability(
        subject: Subject,
        element: Element,
        scope: JavaNullabilityScope,
    ): JavaNullability {
        return nullabilityBackend.query(subject, element, scope)
    }

    override fun reportIssue(issue: Issue) {
        // check confidence level that needed
        if (confidenceLevel <= issue.confidenceLevel) {
            // Some processors need to update the details in the issue during process,
            // so remove the old issue first
            issues.remove(issue)
            issues.add(issue)
        }
    }

    override fun reportIssues(issue: List<Issue>) {
        issue.forEach {
            reportIssue(it)
        }
    }

    override fun resetContext() {
        issues.clear()
        stats.clear()
    }

    override fun reportStatistics(statistics: Statistics) {
        stats.add(statistics)
    }
}