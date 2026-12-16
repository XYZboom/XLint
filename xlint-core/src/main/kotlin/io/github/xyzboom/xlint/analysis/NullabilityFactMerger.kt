package io.github.xyzboom.xlint.analysis

/**
 * Single merge implementation shared by composite and scoped backends.
 *
 * Facts are applied in ascending priority order (later/higher priority wins).
 * Non-nullability properties and [JavaNullability.UNKNOWN] values are ignored
 * so an imprecise source can never erase a precise fact.
 */
object NullabilityFactMerger {
    fun merge(sources: List<Pair<Int, List<NullabilityFact>>>): JavaNullabilityModel {
        val merged = LinkedHashMap<Pair<Subject, Element>, NullabilityFact>()
        for ((_, facts) in sources.sortedBy { it.first }) {
            for (fact in facts) {
                if (fact.property != NULLABILITY_PROPERTY) continue
                if (fact.value == JavaNullability.UNKNOWN) continue
                merged[fact.subject to fact.element] = fact
            }
        }
        if (merged.isEmpty()) return JavaNullabilityModel.EMPTY
        return JavaNullabilityModel.fromSnapshot(
            NullabilitySnapshot(facts = merged.values.toList())
        )
    }

    fun mergeModels(models: List<JavaNullabilityModel>): JavaNullabilityModel {
        return merge(models.mapIndexed { index, model -> index to model.facts() })
    }
}
