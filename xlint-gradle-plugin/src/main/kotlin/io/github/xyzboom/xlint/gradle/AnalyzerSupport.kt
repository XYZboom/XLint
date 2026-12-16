package io.github.xyzboom.xlint.gradle

/**
 * Extension point for build-driven analyzers integrated by the Gradle plugin.
 * Each support object owns its own tasks/options and participates generically in
 * backend option enrichment and scope fallback.
 */
internal interface AnalyzerSupport {
    fun configure()
    fun enrichBackendOptions(backendId: String, options: MutableMap<String, String>)
    fun applyScopeFallback(
        scopedIds: MutableMap<String, String>,
        scopedOptions: MutableMap<String, MutableMap<String, String>>,
    )
}
