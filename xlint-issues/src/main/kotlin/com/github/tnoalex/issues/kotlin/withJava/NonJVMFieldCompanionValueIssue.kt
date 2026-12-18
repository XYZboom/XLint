package com.github.tnoalex.issues.kotlin.withJava

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.XLintIssueBundle
import com.github.tnoalex.issues.Issue
import com.github.tnoalex.issues.Severity

class NonJVMFieldCompanionValueIssue(
    affectedFile: String,
    val propertyName: String,
    content: String?,
    startPosition: Pair<Int, Int>
) : Issue(
    XLintIssueBundle.message("issue.name.NonJVMFieldCompanionValueIssue"),
    Severity.SUGGESTION,
    ConfidenceLevel.COMPLETELY_TRUSTWORTHY,
    AnalysisHierarchyEnum.MEMBER,
    hashSetOf(affectedFile),
    content,
    startPosition
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        if (!super.equals(other)) return false

        other as NonJVMFieldCompanionValueIssue

        if (propertyName != other.propertyName) return false

        return true
    }

    override fun hashCode(): Int {
        var result = super.hashCode()
        result = 31 * result + propertyName.hashCode()
        return result
    }
}