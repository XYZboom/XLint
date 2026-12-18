package com.github.tnoalex.issues.kotlin

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.XLintIssueBundle
import com.github.tnoalex.issues.FunctionTypeIssue
import com.github.tnoalex.issues.Severity

class ComplexKotlinFunctionIssue(
    affectedFile: String,
    functionFqName: String,
    valueParamList: List<String>,
    startPosition: Pair<Int, Int>,
    val circleComplexity: Int
) : FunctionTypeIssue(
    XLintIssueBundle.message("issue.name.ComplexKotlinFunctionIssue"),
    Severity.CODE_SMELL,
    ConfidenceLevel.COMPLETELY_TRUSTWORTHY,
    AnalysisHierarchyEnum.MEMBER,
    hashSetOf(affectedFile),
    null,
    functionFqName,
    valueParamList,
    startPosition
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        if (!super.equals(other)) return false

        other as ComplexKotlinFunctionIssue

        return circleComplexity == other.circleComplexity
    }

    override fun hashCode(): Int {
        var result = super.hashCode()
        result = 31 * result + circleComplexity
        return result
    }
}