package com.github.tnoalex.runner

/**
 * Internal build-time fact emitted by NullAway/library-model analysis.
 * This is not a wire protocol: converters turn these directly into annotated
 * stub classfiles/JARs.
 */
data class StubFact(
    val owner: String,
    val name: String,
    val descriptor: String,
    val subjectKind: String,
    val elementKind: String,
    val parameterIndex: Int?,
    val value: String,
) {
    fun key(): String = "$owner#$name$descriptor#$subjectKind#$elementKind#${parameterIndex ?: ""}"
}

typealias Fact = StubFact

data class ConversionResult(
    val classCount: Int,
    val facts: List<StubFact>,
)
