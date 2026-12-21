package com.github.tnoalex.runner

/** Provenance of a nullability fact, in increasing precedence order. */
enum class FactOrigin(val priority: Int) {
    /** Fixed table/handwritten assumption (DefaultLibraryModels, JSpecify JDK snapshot, curated). */
    HARDCODED_MODEL(0),
    UNKNOWN(1),
    /** Derived by the NullAway/NullAwayAnnotator analysis pipeline. */
    ANALYSIS(2),
    /** Explicit annotation already present in the original classfile. */
    ORIGINAL_ANNOTATION(3),
}

/** Provenance of an annotated stub JAR. */
enum class StubOrigin(val marker: String, val priority: Int) {
    /** Stub built from hardcoded/model/annotation tables (`library-models-stub.jar`). */
    LIBRARY_MODEL("library-model", 0),
    /** Unknown/external stub JAR. */
    UNKNOWN("unknown", 1),
    /** Stub produced by NullAwayAnnotator analysis (`stub.jar`, dependency-source stubs). */
    ANALYSIS("analysis", 2);

    companion object {
        const val MARKER_ENTRY = "META-INF/xlint-stub-origin"

        fun fromMarker(value: String?): StubOrigin {
            val normalized = value?.trim()?.lowercase() ?: return UNKNOWN
            return entries.firstOrNull { it.marker == normalized } ?: UNKNOWN
        }
    }
}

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
    val origin: FactOrigin = FactOrigin.UNKNOWN,
) {
    fun key(): String = "$owner#$name$descriptor#$subjectKind#$elementKind#${parameterIndex ?: ""}"
}

typealias Fact = StubFact

data class ConversionResult(
    val classCount: Int,
    val facts: List<StubFact>,
)
