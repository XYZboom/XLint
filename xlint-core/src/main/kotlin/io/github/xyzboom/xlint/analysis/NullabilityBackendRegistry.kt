package io.github.xyzboom.xlint.analysis

import io.github.xyzboom.xlint.compiler.ICompilerEnvContext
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

    /**
     * Creates a backend that may need access to the analysis environment, for
     * example a source-only backend that walks the Java PSI already loaded by
     * the Kotlin Analysis API session.
     */
    fun create(options: Map<String, String>, environment: ICompilerEnvContext?): NullabilityBackend {
        return create(options)
    }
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

    fun create(
        id: String,
        options: Map<String, String> = emptyMap(),
        environment: ICompilerEnvContext? = null,
    ): NullabilityBackend {
        val provider = providers[id] ?: throw IllegalArgumentException(
            "Unknown nullability backend '$id'. Available: ${providers.keys.sorted().joinToString()}"
        )
        return provider.create(options, environment)
    }

    fun availableIds(): Set<String> = providers.keys

    companion object {
        /**
         * Builds the default registry: the built-in backend plus any providers
         * discovered through [ServiceLoader].
         */
        @JvmStatic
        fun default(): NullabilityBackendRegistry {
            val providers = listOf(DefaultNullabilityBackendProvider, SourceNullabilityBackendProvider) +
                ServiceLoader.load(NullabilityBackendProvider::class.java).toList()
            return NullabilityBackendRegistry(providers)
        }
    }
}
