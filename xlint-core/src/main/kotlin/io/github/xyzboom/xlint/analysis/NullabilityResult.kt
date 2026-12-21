package io.github.xyzboom.xlint.analysis

/** Result of reading Java nullability from KAA stub types or PSI annotations. */
enum class JavaNullability {
    NULLABLE,
    NONNULL,
    UNKNOWN,
}

/** Part of a Java declaration inspected by XLint nullability helpers. */
sealed interface Element {
    data object Return : Element

    data class Parameter(val index: Int) : Element {
        init {
            require(index >= 0) { "Parameter index must be non-negative" }
        }
    }

    data object Field : Element
}
