package io.github.xyzboom.xlint.gradle

import org.gradle.api.Action
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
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

    /**
     * Optional allow-list of source files to analyze. Relative paths are
     * resolved against the project directory; absolute paths are accepted.
     * When empty, all files in the selected source set are analyzed.
     */
    val includeFiles: ListProperty<String> =
        objects.listProperty(String::class.java).convention(emptyList())

    /** Global nullability backend id (`default`, `source`, `jar-infer`; Gradle-only `nullaway`). */
    val nullabilityBackend: Property<String> = objects.property(String::class.java).convention("default")

    /** Per-scope backend ids, for example `jar` -> `jar-infer`, `source` -> `source`. */
    val nullabilityBackends: MapProperty<String, String> =
        objects.mapProperty(String::class.java, String::class.java)

    /** Backend-specific options; scope can be encoded in the key, e.g. `jar:cacheDir`. */
    val nullabilityBackendOptions: MapProperty<String, String> =
        objects.mapProperty(String::class.java, String::class.java)

    /** Console diagnostics and exported report formats. */
    val report: XLintReportExtension = objects.newInstance(XLintReportExtension::class.java)

    fun report(action: Action<in XLintReportExtension>) {
        action.execute(report)
    }

    /** Gradle-only NullAwayAnnotator task and snapshot converter configuration. */
    val nullAwayAnnotator: XLintNullAwayAnnotatorExtension =
        objects.newInstance(XLintNullAwayAnnotatorExtension::class.java)

    fun nullAwayAnnotator(action: Action<in XLintNullAwayAnnotatorExtension>) {
        action.execute(nullAwayAnnotator)
    }

    /** Minimum confidence level. */
    val confidenceLevel: Property<String> = objects.property(String::class.java).convention("LOW")

    /** Minimum severity level. */
    val severityLevel: Property<String> = objects.property(String::class.java).convention("SUGGESTION")

    /** Optional directory for the nullability overlay cache. */
    val overlayCacheDir: DirectoryProperty = objects.directoryProperty()

    /**
     * Processor simple names to run exclusively (allow-list). Empty means all
     * processors are enabled. For example: `listOf("UnUsedImportProcessor")`.
     * Mutually exclusive with [disabledProcessors].
     */
    val enabledProcessors: ListProperty<String> =
        objects.listProperty(String::class.java).convention(emptyList())

    /**
     * Processor simple names to skip (deny-list). Empty means no processor is
     * skipped. Mutually exclusive with [enabledProcessors].
     */
    val disabledProcessors: ListProperty<String> =
        objects.listProperty(String::class.java).convention(emptyList())

    /** Optional JDK home passed to XLint as `-jh/--jdk-home`. */
    val jdkHome: Property<String> = objects.property(String::class.java)

    val kotlinVersion: Property<String> = objects.property(String::class.java).convention("2.3")

    val apiVersion: Property<String> = objects.property(String::class.java).convention("2.3")

    val jvmTarget: Property<String> = objects.property(String::class.java).convention("1.8")

    /** Make `xlintCheck` depend on the source set's compile/classes task. */
    val dependsOnCompile: Property<Boolean> = objects.property(Boolean::class.java).convention(false)

    /**
     * Make `xlintCheck` depend on tasks producing compile/runtime classpath
     * files (for example JARs of sibling Gradle projects), so that dependency
     * classes exist before the analyzer starts. Defaults to true.
     */
    val dependsOnDependencies: Property<Boolean> =
        objects.property(Boolean::class.java).convention(true)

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
