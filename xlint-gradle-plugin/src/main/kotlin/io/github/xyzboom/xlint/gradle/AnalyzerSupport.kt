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
    /** Adds analyzer-owned task dependencies to the XLint check task. */
    fun applyTaskDependencies(task: TaskProvider<out Task>) {}

    /** Returns annotated stub JARs produced by this analyzer. */
    fun stubJars(): List<java.io.File> = emptyList()
}
