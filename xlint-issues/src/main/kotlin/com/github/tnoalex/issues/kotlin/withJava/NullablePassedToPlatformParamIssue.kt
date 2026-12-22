package com.github.tnoalex.issues.kotlin.withJava

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.*

class NullablePassedToPlatformParamIssue(
    affectedFile: String,
    content: String,
    startPosition: Pair<Int, Int>,
    val calledFunctionFile: String,
    val calledFunctionName: String,
    val calledFunctionStartLine: Int,
    val parameterIndex: Int,
    anchor: IssueAnchor? = null,
    anchorRole: String? = if (anchor != null) "parameter" else null,
) : Issue(
    XLintIssueBundle.message("issue.name.NullablePassedToPlatformParamIssue"),
    Severity.POSSIBLE_BUG,
    normal,
    AnalysisHierarchyEnum.EXPRESSION,
    hashSetOf(affectedFile),
    content,
    startPosition,
    anchor,
    anchorRole
) {
    companion object {
        @JvmStatic
        val normal: ConfidenceLevel = ConfidenceLevel.MEDIUM
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        if (!super.equals(other)) return false

        other as NullablePassedToPlatformParamIssue

        if (calledFunctionFile != other.calledFunctionFile) return false
        if (calledFunctionName != other.calledFunctionName) return false
        if (calledFunctionStartLine != other.calledFunctionStartLine) return false
        if (parameterIndex != other.parameterIndex) return false

        return true
    }

    override fun hashCode(): Int {
        var result = super.hashCode()
        result = 31 * result + calledFunctionFile.hashCode()
        result = 31 * result + calledFunctionName.hashCode()
        result = 31 * result + calledFunctionStartLine
        result = 31 * result + parameterIndex
        return result
    }

}