package io.github.xyzboom.xlint.analysis

/**
 * In-memory lookup table consumed by XLint rules.
 *
 * Missing entries and [JavaNullability.UNKNOWN] facts both mean "no confident
 * answer"; callers must fall back to the existing platform-type behavior.
 */
class JavaNullabilityModel private constructor(
    private val values: Map<Pair<Subject, Element>, JavaNullability>,
) {
    fun lookup(subject: Subject, element: Element): JavaNullability {
        return values[subject to element] ?: JavaNullability.DEFAULT
    }

    fun isEmpty(): Boolean = values.isEmpty()

    fun facts(): List<NullabilityFact> = values.map { (key, value) ->
        NullabilityFact(subject = key.first, element = key.second, value = value)
    }

    companion object {
        val EMPTY = JavaNullabilityModel(emptyMap())

        fun fromSnapshot(snapshot: NullabilitySnapshot): JavaNullabilityModel {
            val values = HashMap<Pair<Subject, Element>, JavaNullability>()
            for (fact in snapshot.facts) {
                if (fact.property == NULLABILITY_PROPERTY) {
                    values[fact.subject to fact.element] = fact.value
                }
            }
            return if (values.isEmpty()) EMPTY else JavaNullabilityModel(values)
        }
    }
}
