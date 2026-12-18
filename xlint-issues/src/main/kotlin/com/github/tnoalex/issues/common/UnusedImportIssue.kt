package com.github.tnoalex.issues.common

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.XLintIssueBundle
import com.github.tnoalex.issues.Issue
import com.github.tnoalex.issues.Severity

class UnusedImportIssue(
    affectedFiles: HashSet<String>,
    val unusedImports: List<String>,
    val startLine: Int
) : Issue(
    XLintIssueBundle.message("issue.name.UnusedImportIssue"),
    Severity.CODE_SMELL,
    ConfidenceLevel.COMPLETELY_TRUSTWORTHY,
    AnalysisHierarchyEnum.FILE,
    affectedFiles,
    null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        if (!super.equals(other)) return false

        other as UnusedImportIssue

        if (startLine != other.startLine) return false
        return unusedImports == other.unusedImports
    }

    override fun hashCode(): Int {
        var result = super.hashCode()
        result = 31 * result + unusedImports.hashCode()
        result = 31 * result + startLine
        return result
    }
}
