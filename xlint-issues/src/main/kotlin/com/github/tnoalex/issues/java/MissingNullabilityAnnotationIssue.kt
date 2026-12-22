package com.github.tnoalex.issues.java

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.XLintIssueBundle
import com.github.tnoalex.issues.Issue
import com.github.tnoalex.issues.IssueAnchor
import com.github.tnoalex.issues.Severity

class MissingNullabilityAnnotationIssue(
    affectedFile: String,
    val classFqName: String?,
    val functionName: String,
    startPosition: Pair<Int, Int>,
    val target: String,
    val parameterIndex: Int? = null,
    val parameterName: String? = null,
    anchor: IssueAnchor? = null,
    anchorRole: String? = if (anchor != null) target else null,
): Issue(
    XLintIssueBundle.message("issue.name.MissingNullabilityAnnotation"),
    Severity.SUGGESTION,
    ConfidenceLevel.LOW,
    AnalysisHierarchyEnum.MEMBER,
    hashSetOf(affectedFile),
    null,
    startPosition,
    anchor,
    anchorRole
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MissingNullabilityAnnotationIssue) return false
        if (!super.equals(other)) return false

        if (classFqName != other.classFqName) return false
        if (functionName != other.functionName) return false
        if (target != other.target) return false
        if (parameterIndex != other.parameterIndex) return false
        if (parameterName != other.parameterName) return false

        return true
    }

    override fun hashCode(): Int {
        var result = super.hashCode()
        result = 31 * result + (classFqName?.hashCode() ?: 0)
        result = 31 * result + functionName.hashCode()
        result = 31 * result + target.hashCode()
        result = 31 * result + (parameterIndex?.hashCode() ?: 0)
        result = 31 * result + (parameterName?.hashCode() ?: 0)
        return result
    }
}
