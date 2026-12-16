package io.github.xyzboom.xlint.gradle

import org.gradle.api.Named
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import javax.inject.Inject

/**
 * Contribution point for Gradle-only analyzers.
 *
 * Other Gradle plugins can register an analyzer under [XLintExtension.externalAnalyzers]
 * with the task that produces its result and any files/options XLint needs:
 *
 * ```kotlin
 * xlint {
 *     externalAnalyzers {
 *         register("nullaway") {
 *             taskName.set("nullAwaySnapshot")
 *             outputFiles.from(layout.buildDirectory.file("nullaway-annotator/snapshot.json"))
 *             scope.set("source")
 *             backendId.set("nullaway")
 *             backendOptions.put("file", "{output}")
 *         }
 *     }
 * }
 * ```
 *
 * The `xlintCheck` task depends on [taskName], treats [outputFiles] as inputs,
 * and passes [backendId] and [backendOptions] into the structured XLint run
 * configuration (no CLI arguments are built). In option values, `{output}`
 * expands to the first output file and `{outputs}` expands to all output files
 * joined with the platform path separator. A backend adapter can also be added
 * to the public `xlintToolClasspath` configuration.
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

    /** Optional XLint declaration scope (`jar` or `source`) for this analyzer. */
    val scope: Property<String> = objects.property(String::class.java)

    /** XLint nullability backend id supplied by this analyzer. */
    val backendId: Property<String> = objects.property(String::class.java)

    /** Backend-specific options; values may use `{output}` / `{outputs}`. */
    val backendOptions: MapProperty<String, String> =
        objects.mapProperty(String::class.java, String::class.java)
}
