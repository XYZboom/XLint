package io.github.xyzboom.xlint.analysis

/**
 * Server-side contract of the XLint Analysis Protocol.
 *
 * A transport adapter (for example, a JSON-RPC server) can expose these
 * operations without changing the model used by XLint.
 */
interface NullabilityQueryService {
    fun query(
        subject: Subject,
        element: Element,
        property: String = NULLABILITY_PROPERTY,
    ): JavaNullability

    fun snapshot(properties: List<String> = listOf(NULLABILITY_PROPERTY)): NullabilitySnapshot
}

/**
 * Default query service: returns [JavaNullability.DEFAULT] for every query and
 * an empty snapshot. It keeps XLint on the existing platform-type path until a
 * real backend is configured.
 */
class DefaultNullabilityQueryService : NullabilityQueryService {
    override fun query(subject: Subject, element: Element, property: String): JavaNullability {
        requireSupportedProperty(property)
        return JavaNullability.DEFAULT
    }

    override fun snapshot(properties: List<String>): NullabilitySnapshot {
        properties.forEach(::requireSupportedProperty)
        return NullabilitySnapshot()
    }

    private fun requireSupportedProperty(property: String) {
        require(property == NULLABILITY_PROPERTY) { "Unsupported property: $property" }
    }
}
