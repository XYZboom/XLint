package com.github.tnoalex.issues.kotlin.withJava.nonnullAssertion

import com.github.tnoalex.issues.*

class NonNullAssertionOnPlatformTypeIssue(
    affectedFile: String,
    content: String,
    startPosition: Pair<Int, Int>,
) : NonNullAssertionIssue(
    XLintIssueBundle.message("issue.name.NonNullAssertionOnPlatformTypeIssue"),
    affectedFile,
    content,
    normal,
    startPosition
) {
    companion object {
        @JvmStatic
        val normal: ConfidenceLevel = ConfidenceLevel.LOW
    }
}