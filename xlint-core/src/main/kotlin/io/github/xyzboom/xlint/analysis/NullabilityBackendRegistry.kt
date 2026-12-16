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

data class NullabilityBackendSpec(
    val id: String = "default",
    val options: Map<String, String> = emptyMap(),
)

data class NullabilityBackendConfig(
    val defaultBackend: NullabilityBackendSpec = NullabilityBackendSpec(),
    val scopedBackends: Map<JavaNullabilityScope, NullabilityBackendSpec> = emptyMap(),
)

/**
 * Routes a scoped query to the backend configured for the declaration's
 * origin. A scope without an explicit backend falls back to the global
 * default backend. The global backend is not consulted after a scope-specific
 * backend has been selected.
 */
class ScopedNullabilityBackend(
    private val defaultBackend: NullabilityBackend,
    private val scopedBackends: Map<JavaNullabilityScope, NullabilityBackend> = emptyMap(),
) : NullabilityBackend {
    override fun snapshot(): JavaNullabilityModel {
        val models = listOf(defaultBackend) + scopedBackends.values
        return NullabilityFactMerger.mergeModels(models.map { it.snapshot() })
    }

    override fun query(subject: Subject, element: Element): JavaNullability {
        return defaultBackend.query(subject, element)
    }

    override fun query(
        subject: Subject,
        element: Element,
        scope: JavaNullabilityScope,
    ): JavaNullability {
        return (scopedBackends[scope] ?: defaultBackend).query(subject, element, scope)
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

    fun create(
        config: NullabilityBackendConfig,
        environment: ICompilerEnvContext? = null,
    ): NullabilityBackend {
        val defaultBackend = create(config.defaultBackend.id, config.defaultBackend.options, environment)
        val scopedBackends = config.scopedBackends.mapValues { (_, spec) ->
            create(spec.id, spec.options, environment)
        }
        return ScopedNullabilityBackend(defaultBackend, scopedBackends)
    }

    fun availableIds(): Set<String> = providers.keys

    /**
     * Returns a registry that additionally exposes host-specific providers
     * (for example Gradle-only backends registered by the Gradle runner).
     * When an additional provider has the same id as an existing provider, the
     * later (additional) provider overrides the earlier one.
     */
    fun withProviders(vararg additionalProviders: NullabilityBackendProvider): NullabilityBackendRegistry {
        return NullabilityBackendRegistry(providers.values + additionalProviders)
    }

    companion object {
        /**
         * Builds the default registry: the built-in backend plus any providers
         * discovered through [ServiceLoader].
         */
        @JvmStatic
        fun default(): NullabilityBackendRegistry {
            val providers = listOf(
                DefaultNullabilityBackendProvider,
                SourceNullabilityBackendProvider,
                JarInferNullabilityBackendProvider,
            ) +
                ServiceLoader.load(NullabilityBackendProvider::class.java).toList()
            return NullabilityBackendRegistry(providers)
        }
    }
}
