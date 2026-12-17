package io.github.xyzboom.xlint.gradle

import org.gradle.api.Task
import org.gradle.api.tasks.TaskProvider

/**
 * Extension point for build-driven analyzers integrated by the Gradle plugin.
 * Each support object owns its own tasks/options and participates generically in
 * backend option enrichment and scope fallback.
 */
internal interface AnalyzerSupport {
    fun configure()
    /**
     * Adds analyzer-owned default options. Implementations must be idempotent:
     * the plugin may call this more than once for the same backend/options map.
     */
    fun enrichBackendOptions(backendId: String, options: MutableMap<String, String>)
    fun applyScopeFallback(
        scopedIds: MutableMap<String, String>,
        scopedOptions: MutableMap<String, MutableMap<String, String>>,
    )

    /** Adds analyzer-owned task dependencies to the XLint check task. */
    fun applyTaskDependencies(task: TaskProvider<out Task>) {}
}
