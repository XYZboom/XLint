package com.github.tnoalex.issues.kotlin.withJava.optional

class OptionalUsageIssue(
    affectedFile: String,
    val expression: String,
    val startLine: Int,
) : OptionalInKotlinIssue(affectedFile) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        if (!super.equals(other)) return false

        other as OptionalUsageIssue

        if (expression != other.expression) return false
        if (startLine != other.startLine) return false

        return true
    }

    override fun hashCode(): Int {
        var result = super.hashCode()
        result = 31 * result + expression.hashCode()
        result = 31 * result + startLine
        return result
    }
}
