package io.github.xyzboom.xlint.gradle

import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import javax.inject.Inject

abstract class XLintExtension @Inject constructor(objects: ObjectFactory) {
    /** Enables or disables the generated `xlintCheck` task. */
    val enabled: Property<Boolean> = objects.property(Boolean::class.java).convention(true)

    /** XLint runner version resolved from the configured repositories. */
    val toolVersion: Property<String> = objects.property(String::class.java)

    /** Source set analyzed by `xlintCheck` (default: `main`). */
    val sourceSet: Property<String> = objects.property(String::class.java).convention("main")

    /** Global nullability backend id (`default`, `source`, `jar-infer`, ...). */
    val nullabilityBackend: Property<String> = objects.property(String::class.java).convention("default")

    /** Per-scope backend ids, for example `jar` -> `jar-infer`, `source` -> `source`. */
    val nullabilityBackends: MapProperty<String, String> =
        objects.mapProperty(String::class.java, String::class.java)

    /** Backend-specific options; scope can be encoded in the key, e.g. `jar:cacheDir`. */
    val nullabilityBackendOptions: MapProperty<String, String> =
        objects.mapProperty(String::class.java, String::class.java)

    /** Directory receiving the generated report. Defaults to `build/reports/xlint`. */
    val reportDir: DirectoryProperty = objects.directoryProperty()

    /** Report format: JSON, XML, HTML, or TEXT. */
    val resultFormat: Property<String> = objects.property(String::class.java).convention("JSON")

    /** Print one diagnostic line per issue to the Gradle task output. */
    val consoleReport: Property<Boolean> = objects.property(Boolean::class.java).convention(true)

    /** Export the analysis report file. Disabled by default (console diagnostics only). */
    val jsonReport: Property<Boolean> = objects.property(Boolean::class.java).convention(false)

    /** Minimum confidence level. */
    val confidenceLevel: Property<String> = objects.property(String::class.java).convention("LOW")

    /** Minimum severity level. */
    val severityLevel: Property<String> = objects.property(String::class.java).convention("SUGGESTION")

    /** Optional JDK home passed to XLint as `-jh/--jdk-home`. */
    val jdkHome: Property<String> = objects.property(String::class.java)

    val kotlinVersion: Property<String> = objects.property(String::class.java).convention("2.3")

    val apiVersion: Property<String> = objects.property(String::class.java).convention("2.3")

    val jvmTarget: Property<String> = objects.property(String::class.java).convention("1.8")

    /** Make `xlintCheck` depend on the source set's compile/classes task. */
    val dependsOnCompile: Property<Boolean> = objects.property(Boolean::class.java).convention(false)

    /**
     * Gradle-only analyzer contributions. Other Gradle plugins can register
     * analyzer tasks and their outputs/backend options here; `xlintCheck`
     * automatically depends on them and forwards their configuration to XLint.
     */
    val externalAnalyzers: NamedDomainObjectContainer<XLintAnalyzerSpec> =
        objects.domainObjectContainer(XLintAnalyzerSpec::class.java) { name ->
            objects.newInstance(XLintAnalyzerSpec::class.java, name)
        }
}
