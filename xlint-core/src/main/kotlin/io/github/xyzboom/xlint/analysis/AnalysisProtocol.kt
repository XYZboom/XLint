package io.github.xyzboom.xlint.analysis

const val ANALYSIS_PROTOCOL_VERSION = "0.1"
const val NULLABILITY_PROPERTY = "nullability"

/**
 * Three-valued nullability result defined by the XLint Analysis Protocol.
 *
 * [UNKNOWN] is the default: it means the backend has no confident answer and
 * XLint must keep its existing platform-type behavior.
 */
enum class JavaNullability(val wireValue: String) {
    NULLABLE("nullable"),
    NONNULL("nonNull"),
    UNKNOWN("unknown");

    companion object {
        val DEFAULT = UNKNOWN
    }
}

/**
 * Origin of a Java declaration. Backends can be selected independently for
 * source declarations and binary JAR/class-file declarations.
 */
enum class JavaNullabilityScope(val cliValue: String) {
    SOURCE("source"),
    JAR("jar");

    companion object {
        fun fromCliValue(value: String): JavaNullabilityScope? {
            return entries.firstOrNull { it.cliValue == value.lowercase() }
        }
    }
}

/**
 * Identifies a declaration that can be queried through the analysis protocol.
 */
sealed interface Subject {
    val language: String

    data class JavaMethod(
        val owner: String,
        val name: String,
        val descriptor: String,
    ) : Subject {
        override val language: String = "java"
    }

    data class JavaField(
        val owner: String,
        val name: String,
        val descriptor: String,
    ) : Subject {
        override val language: String = "java"
    }

    data class Position(
        override val language: String,
        val uri: String,
        val line: Int,
        val character: Int,
    ) : Subject
}

/**
 * Selects the part of a [Subject] whose property is queried.
 */
sealed interface Element {
    data object Return : Element

    data class Parameter(val index: Int) : Element {
        init {
            require(index >= 0) { "Parameter index must be non-negative" }
        }
    }

    data object Field : Element
}

data class NullabilityFact(
    val subject: Subject,
    val element: Element,
    val property: String = NULLABILITY_PROPERTY,
    val value: JavaNullability,
)

data class NullabilitySnapshot(
    val protocolVersion: String = ANALYSIS_PROTOCOL_VERSION,
    val facts: List<NullabilityFact> = emptyList(),
)
