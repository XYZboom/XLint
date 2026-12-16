package io.github.xyzboom.xlint.analysis

import java.util.ServiceLoader

/**
 * Factory for a named nullability backend.
 *
 * Plugins can either pass a [NullabilityBackend] directly to the analysis
 * application or register a provider through [NullabilityBackendRegistry].
 */
interface NullabilityBackendProvider {
    val id: String
    fun create(options: Map<String, String> = emptyMap()): NullabilityBackend
}

object DefaultNullabilityBackendProvider : NullabilityBackendProvider {
    override val id: String = "default"

    override fun create(options: Map<String, String>): NullabilityBackend {
        return NullabilityQueryClient(DefaultNullabilityQueryService())
    }
}

class NullabilityBackendRegistry(
    providers: Iterable<NullabilityBackendProvider>,
) {
    private val providers: Map<String, NullabilityBackendProvider> =
        providers.associateBy { it.id }

    fun create(id: String, options: Map<String, String> = emptyMap()): NullabilityBackend {
        val provider = providers[id] ?: throw IllegalArgumentException(
            "Unknown nullability backend '$id'. Available: ${providers.keys.sorted().joinToString()}"
        )
        return provider.create(options)
    }

    fun availableIds(): Set<String> = providers.keys

    companion object {
        /**
         * Builds the default registry: the built-in backend plus any providers
         * discovered through [ServiceLoader].
         */
        @JvmStatic
        fun default(): NullabilityBackendRegistry {
            val providers = listOf(DefaultNullabilityBackendProvider) +
                ServiceLoader.load(NullabilityBackendProvider::class.java).toList()
            return NullabilityBackendRegistry(providers)
        }
    }
}
