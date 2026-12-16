package io.github.xyzboom.xlint.analysis

/**
 * Client-side adapter between a [NullabilityQueryService] and XLint rules.
 *
 * The snapshot is cached because rules perform many lookups during one
 * analysis run. [query] remains available for backends that resolve symbols on
 * demand.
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

class NullabilityQueryClient(
    private val service: NullabilityQueryService,
) : NullabilityBackend {
    private val cachedSnapshot: JavaNullabilityModel by lazy {
        JavaNullabilityModel.fromSnapshot(service.snapshot())
    }

    override fun snapshot(): JavaNullabilityModel = cachedSnapshot

    override fun query(subject: Subject, element: Element): JavaNullability {
        val cached = cachedSnapshot.lookup(subject, element)
        if (cached != JavaNullability.UNKNOWN) {
            return cached
        }
        return service.query(subject, element)
    }
}
