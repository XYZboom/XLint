package io.github.xyzboom.xlint.gradle

import org.gradle.api.Named
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import javax.inject.Inject

/**
 * Contribution point for Gradle-only analyzers.
 *
 * Other Gradle plugins can register an analyzer under [XLintExtension.externalAnalyzers]
 * with the task that produces its output files. `xlintCheck` depends on [taskName] and
 * treats [outputFiles] as task inputs.
 */
abstract class XLintAnalyzerSpec @Inject constructor(
    private val specName: String,
    objects: ObjectFactory,
) : Named {
    override fun getName(): String = specName

    /** Gradle task that produces this analyzer's outputs. */
    val taskName: Property<String> = objects.property(String::class.java)

    /** Files or directories produced by the analyzer. */
    val outputFiles: ConfigurableFileCollection = objects.fileCollection()
}
