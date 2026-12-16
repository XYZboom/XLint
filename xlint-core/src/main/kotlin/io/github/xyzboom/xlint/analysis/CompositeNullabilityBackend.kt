package io.github.xyzboom.xlint.analysis

/**
 * One source of nullability facts for [CompositeNullabilityBackend].
 *
 * Higher [priority] values win when multiple sources provide a fact for the
 * same subject/element. `UNKNOWN` facts are ignored so they never erase a
 * more precise fact from another source.
 */
interface NullabilityFactSource {
    val priority: Int
    fun facts(): List<NullabilityFact>
}

/**
 * Loads facts from a snapshot adapter as one fact source.
 */
class SnapshotFileFactSource(
    private val adapter: NullabilityModelAdapter,
    override val priority: Int,
) : NullabilityFactSource {
    override fun facts(): List<NullabilityFact> = adapter.loadSnapshot().facts
}

/**
 * Merges facts from multiple analyzers/adapters into one model.
 *
 * Sources are applied in ascending priority order, so a higher priority source
 * deterministically overrides a lower priority source for the same
 * `(subject, element)` pair. Equal priorities keep the later source in the
 * source list; callers should pass a deterministic order.
 */
class CompositeNullabilityBackend(
    private val sources: List<NullabilityFactSource>,
) : NullabilityBackend {
    private val model: JavaNullabilityModel by lazy {
        NullabilityFactMerger.merge(
            sources.map { source -> source.priority to source.facts() }
        )
    }

    override fun snapshot(): JavaNullabilityModel = model

    override fun query(subject: Subject, element: Element): JavaNullability {
        return model.lookup(subject, element)
    }
}
