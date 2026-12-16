package io.github.xyzboom.xlint.analysis

/**
 * Client-side nullability query interface consumed by XLint rules.
 */
interface NullabilityBackend {
    fun snapshot(): JavaNullabilityModel
    fun query(subject: Subject, element: Element): JavaNullability

    fun query(
        subject: Subject,
        element: Element,
        scope: JavaNullabilityScope,
    ): JavaNullability = query(subject, element)
}
