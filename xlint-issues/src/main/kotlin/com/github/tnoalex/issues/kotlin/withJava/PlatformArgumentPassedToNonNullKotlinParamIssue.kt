package com.github.tnoalex.issues.kotlin.withJava

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.*

class PlatformArgumentPassedToNonNullKotlinParamIssue(
    affectedFile: String,
    content: String,
    startPosition: Pair<Int, Int>,
    val kotlinFunctionName: String,
    val parameterIndex: Int,
    anchor: IssueAnchor? = null,
    anchorRole: String? = if (anchor != null) "parameter" else null,
) : Issue(
    XLintIssueBundle.message("issue.name.PlatformArgumentPassedToNonNullKotlinParamIssue"),
    Severity.CODE_SMELL,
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
        other as PlatformArgumentPassedToNonNullKotlinParamIssue
        return kotlinFunctionName == other.kotlinFunctionName && parameterIndex == other.parameterIndex
    }

    override fun hashCode(): Int = 31 * (31 * (31 * super.hashCode() + kotlinFunctionName.hashCode())) + parameterIndex
}
