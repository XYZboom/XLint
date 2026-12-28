package io.github.xyzboom.xlint

import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.Issue
import com.github.tnoalex.statistics.Statistics
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import io.github.xyzboom.xlint.analysis.isUnresolved
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.KaType

class XLintContext(
    override var session: KaSession,
    override var confidenceLevel: ConfidenceLevel = ConfidenceLevel.DEFAULT,
    val debugUnresolvedTypes: Boolean = false,
) : IContext {
    override val issues = HashSet<Issue>()
    override val stats = ArrayList<Statistics>()

    // Repeated visits to a source range represent one suppressed site.
    private val unresolvedSites = HashSet<Pair<String, TextRange>>()
    val suppressedUnresolvedTypes: Int get() = unresolvedSites.size
    val unresolvedSummary: String
        get() = "$suppressedUnresolvedTypes records suppressed due to unresolved types"

    fun skipUnresolved(site: PsiElement?, vararg types: KaType): Boolean {
        if (types.none { session.isUnresolved(it) }) return false
        if (site == null) return true
        val file = site.containingFile.virtualFile.path
        if (unresolvedSites.add(file to site.textRange) && debugUnresolvedTypes) {
            System.err.println("unresolved: $file@${site.textOffset} ${site.text}")
        }
        return true
    }

    inline fun <R> analyze(action: KaSession.() -> R): R {
        return session.action()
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
        unresolvedSites.clear()
    }

    override fun reportStatistics(statistics: Statistics) {
        stats.add(statistics)
    }
}