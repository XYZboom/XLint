package com.github.tnoalex.issues.kotlin.withJava.optional

class OptionalUsageIssue(
    affectedFile: String,
    val expression: String,
    startPosition: Pair<Int, Int>,
) : OptionalInKotlinIssue(affectedFile, startPosition) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        if (!super.equals(other)) return false

        other as OptionalUsageIssue

        if (expression != other.expression) return false

        return true
    }

    override fun hashCode(): Int {
        var result = super.hashCode()
        result = 31 * result + expression.hashCode()
        return result
    }
}
