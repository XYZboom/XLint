package com.github.tnoalex.issues.kotlin.withJava

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.Issue
import com.github.tnoalex.issues.IssueAnchor
import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.XLintIssueBundle

class KotlinInheritJavaNullabilityInconsistencyIssue(
    affectedFile: String,
    val classFqName: String?,
    val functionName: String,
    startPosition: Pair<Int, Int>,
    val parameterIndex: Int?,
    val returnTypeInconsistent: Boolean,
    anchor: IssueAnchor? = null,
    anchorRole: String? = if (anchor != null) {
        if (returnTypeInconsistent) "return" else "parameter"
    } else null,
    detail: String? = null,
    confidence: ConfidenceLevel = ConfidenceLevel.LOW,
) : Issue(
    XLintIssueBundle.message("issue.name.KotlinInheritJavaNullabilityInconsistencyIssue"),
    Severity.CODE_SMELL,
    confidence,
    AnalysisHierarchyEnum.MEMBER,
    hashSetOf(affectedFile),
    detail,
    startPosition,
    anchor,
    anchorRole
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        if (!super.equals(other)) return false

        other as KotlinInheritJavaNullabilityInconsistencyIssue

        if (classFqName != other.classFqName) return false
        if (functionName != other.functionName) return false
        if (parameterIndex != other.parameterIndex) return false
        if (returnTypeInconsistent != other.returnTypeInconsistent) return false
        return true
    }

    override fun hashCode(): Int {
        var result = super.hashCode()
        result = 31 * result + (classFqName?.hashCode() ?: 0)
        result = 31 * result + functionName.hashCode()
        result = 31 * result + (parameterIndex?.hashCode() ?: 0)
        result = 31 * result + returnTypeInconsistent.hashCode()
        return result
    }
}
