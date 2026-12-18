package com.github.tnoalex.issues.kotlin.withJava

import com.github.tnoalex.AnalysisHierarchyEnum
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.XLintIssueBundle
import com.github.tnoalex.issues.FunctionTypeIssue
import com.github.tnoalex.issues.Severity

class NonJVMStaticCompanionFunctionIssue(
    affectedFile: String,
    functionFqName: String,
    valueParamList: List<String>?,
    startPosition: Pair<Int, Int>,
    content: String?
) : FunctionTypeIssue(
    XLintIssueBundle.message("issue.name.NonJVMStaticCompanionFunctionIssue"),
    Severity.SUGGESTION,
    ConfidenceLevel.COMPLETELY_TRUSTWORTHY,
    AnalysisHierarchyEnum.MEMBER,
    hashSetOf(affectedFile),
    content,
    functionFqName,
    valueParamList,
    startPosition
)