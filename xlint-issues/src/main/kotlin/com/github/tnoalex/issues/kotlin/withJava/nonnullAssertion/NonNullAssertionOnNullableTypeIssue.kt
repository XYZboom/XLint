package com.github.tnoalex.issues.kotlin.withJava.nonnullAssertion

import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.IssueAnchor
import com.github.tnoalex.issues.XLintIssueBundle

class NonNullAssertionOnNullableTypeIssue(
    affectedFile: String,
    content: String,
    startPosition: Pair<Int, Int>,
    anchor: IssueAnchor? = null,
    anchorRole: String? = if (anchor != null) "base" else null,
) : NonNullAssertionIssue(
    XLintIssueBundle.message("issue.name.NonNullAssertionOnNullableTypeIssue"),
    affectedFile,
    content,
    normal,
    startPosition,
    anchor,
    anchorRole
) {
    companion object {
        @JvmStatic
        val normal: ConfidenceLevel = ConfidenceLevel.EXTREMELY_LOW
    }
}