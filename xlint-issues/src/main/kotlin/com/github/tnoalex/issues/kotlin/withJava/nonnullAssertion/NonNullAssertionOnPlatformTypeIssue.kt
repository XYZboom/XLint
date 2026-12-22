package com.github.tnoalex.issues.kotlin.withJava.nonnullAssertion

import com.github.tnoalex.issues.*

class NonNullAssertionOnPlatformTypeIssue(
    affectedFile: String,
    content: String,
    startPosition: Pair<Int, Int>,
    anchor: IssueAnchor? = null,
    anchorRole: String? = if (anchor != null) "base" else null,
) : NonNullAssertionIssue(
    XLintIssueBundle.message("issue.name.NonNullAssertionOnPlatformTypeIssue"),
    affectedFile,
    content,
    normal,
    startPosition,
    anchor,
    anchorRole
) {
    companion object {
        @JvmStatic
        val normal: ConfidenceLevel = ConfidenceLevel.LOW
    }
}