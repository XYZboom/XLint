package com.github.tnoalex.issues.kotlin.withJava.nonnullAssertion

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.Issue
import com.github.tnoalex.issues.IssueAnchor
import com.github.tnoalex.issues.Severity

sealed class NonNullAssertionIssue(
    issueName: String,
    affectedFile: String,
    content: String,
    confidenceLevel: ConfidenceLevel,
    startPosition: Pair<Int, Int>,
    anchor: IssueAnchor? = null,
    anchorRole: String? = if (anchor != null) "base" else null,
) : Issue(
    issueName,
    Severity.POSSIBLE_BUG,
    confidenceLevel,
    AnalysisHierarchyEnum.EXPRESSION,
    hashSetOf(affectedFile),
    content,
    startPosition,
    anchor,
    anchorRole
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NonNullAssertionIssue) return false
        if (!super.equals(other)) return false


        return true
    }

    override fun hashCode(): Int {
        var result = super.hashCode()
        return result
    }
}