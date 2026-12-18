package com.github.tnoalex.issues.kotlin

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.*

class OptimizedTailRecursionIssue(
    affectedFile: String,
    functionFqName: String,
    valueParamList: List<String>,
    startPosition: Pair<Int, Int>
) : FunctionTypeIssue(
    XLintIssueBundle.message("issue.name.OptimizedTailRecursionIssue"),
    Severity.SUGGESTION,
    normal,
    AnalysisHierarchyEnum.MEMBER,
    hashSetOf(affectedFile),
    null,
    functionFqName,
    valueParamList,
    startPosition
) {
    companion object {
        @JvmStatic
        val normal: ConfidenceLevel = ConfidenceLevel.HIGH
    }
}
