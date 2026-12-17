package com.github.tnoalex.issues.kotlin.withJava

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.Issue
import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.XLintIssueBundle

class KotlinInheritJavaNullabilityInconsistencyIssue(
    affectedFile: String,
    val classFqName: String?,
    val functionName: String,
    val startLine: Int,
    val parameterIndices: List<Int>,
    val returnTypeInconsistent: Boolean,
) : Issue(
    XLintIssueBundle.message("issue.name.KotlinInheritJavaNullabilityInconsistencyIssue"),
    Severity.CODE_SMELL,
    ConfidenceLevel.LOW,
    AnalysisHierarchyEnum.MEMBER,
    hashSetOf(affectedFile)
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        if (!super.equals(other)) return false

        other as KotlinInheritJavaNullabilityInconsistencyIssue

        if (classFqName != other.classFqName) return false
        if (functionName != other.functionName) return false
        if (startLine != other.startLine) return false
        if (parameterIndices != other.parameterIndices) return false
        if (returnTypeInconsistent != other.returnTypeInconsistent) return false
        return true
    }

    override fun hashCode(): Int {
        var result = super.hashCode()
        result = 31 * result + (classFqName?.hashCode() ?: 0)
        result = 31 * result + functionName.hashCode()
        result = 31 * result + startLine
        result = 31 * result + parameterIndices.hashCode()
        result = 31 * result + returnTypeInconsistent.hashCode()
        return result
    }
}
