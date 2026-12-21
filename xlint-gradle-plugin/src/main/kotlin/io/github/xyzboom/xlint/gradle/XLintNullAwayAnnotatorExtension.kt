package io.github.xyzboom.xlint.gradle

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import javax.inject.Inject

/**
 * Configuration for the Gradle-only NullAwayAnnotator pipeline.
 *
 * The task runs NullAwayAnnotator on a temporary copy of the project, then
 * converts the annotations injected into the compiled Java classes into an XAP
 * snapshot JSON file consumed by the `nullaway` backend.
 *
 * NullAwayAnnotator requires the target project's JavaCompile tasks to be
 * configured with NullAway and AnnotatorScanner. Its config files must use the
 * fixed path `build/nullaway-annotator/annotator/nullaway.xml` and
 * `build/nullaway-annotator/annotator/scanner.xml` relative to the project that
 * applies this plugin.
 */
abstract class XLintNullAwayAnnotatorExtension @Inject constructor(objects: ObjectFactory) {
    /** Enables Java source nullability analysis via `nullAwayAnnotate`/`nullAwayStub` (default: true). */
    val enabled: Property<Boolean> = objects.property(Boolean::class.java).convention(true)

    /** NullAwayAnnotator (`annotator-core`) version resolved from repositories. */
    val version: Property<String> = objects.property(String::class.java)
        .convention(DEFAULT_ANNOTATOR_VERSION)

    /** NullAway version used by the generated dependency-source harness. */
    val nullAwayVersion: Property<String> = objects.property(String::class.java).convention("0.14.4")

    /** Error Prone version used by the generated dependency-source harness. */
    val errorProneVersion: Property<String> = objects.property(String::class.java).convention("2.27.0")

    /** Error Prone Gradle plugin version used by the generated dependency-source harness. */
    val errorPronePluginVersion: Property<String> = objects.property(String::class.java).convention("4.4.0")

    /** JSR-305 version used by the generated dependency-source harness. */
    val jsr305Version: Property<String> = objects.property(String::class.java).convention("3.0.2")

    /**
     * Optional `org.gradle.jvmargs` value written for the generated
     * dependency-source harness. Empty means do not override the target
     * Gradle build's JVM memory settings.
     */
    val dependencyHarnessJvmArgs: Property<String> =
        objects.property(String::class.java).convention("")

    /**
     * Build command that compiles the target project with NullAway and
     * AnnotatorScanner enabled. It is executed from the copied project's
     * directory, so relative wrapper paths such as `./gradlew compileJava` work
     * for single-project builds.
     */
    val buildCommand: Property<String> = objects.property(String::class.java)

    /** Root output directory; defaults to `build/nullaway-annotator`. */
    val outputDir: DirectoryProperty = objects.directoryProperty()

    /** Annotated stub JAR produced from the project Java analysis. */
    val stubFile: RegularFileProperty = objects.fileProperty()

    /**
     * Compiled class directories produced by [buildCommand] and containing
     * the injected annotations. Defaults to all `main` source set class
     * directories in the build; class directories outside the project root are
     * used as-is.
     */
    val classesDirs: ConfigurableFileCollection = objects.fileCollection()

    /** Annotation inserted for inferred nullable elements. */
    val nullableAnnotation: Property<String> =
        objects.property(String::class.java).convention("javax.annotation.Nullable")

    /**
     * Generate a Kotlin declaration skeleton JAR before NullAwayAnnotator runs
     * on mixed Java/Kotlin projects (default: true).
     */
    val kotlinSkeleton: Property<Boolean> =
        objects.property(Boolean::class.java).convention(true)

    /** Skeleton JAR consumed by the mixed-project NullAway analysis pipeline. */
    val kotlinSkeletonJar: RegularFileProperty = objects.fileProperty()

    /** Annotation class passed to Annotator as `-i`. */
    val initializer: Property<String> =
        objects.property(String::class.java).convention("com.uber.nullaway.annotations.Initializer")

    /**
     * Enable NullAwayAnnotator's `-sre` suppression pass. Disabled by default:
     * suppression annotations are not nullability facts and can hide facts
     * already produced by the annotator (for example inside `@NullUnmarked`).
     */
    val suppressRemainingErrors: Property<Boolean> =
        objects.property(Boolean::class.java).convention(false)

    /** Annotation used when [suppressRemainingErrors] is enabled; passed as `-sre`. */
    val suppressRemainingAnnotation: Property<String> =
        objects.property(String::class.java).convention("org.jspecify.annotations.NullUnmarked")

    /** Java parser language level passed to Annotator as `-ll`. */
    val languageLevel: Property<String> =
        objects.property(String::class.java).convention("17")

    /** Include classpath JAR/AAR facts through the JarInfer service. */
    val jarInfer: Property<Boolean> =
        objects.property(Boolean::class.java).convention(true)

    /** Cache directory for JarInfer archive analysis. */
    val jarInferCacheDir: DirectoryProperty = objects.directoryProperty()

    /**
     * Include NullAway's curated JDK/library models in the Gradle-only
     * `nullaway` backend. The snapshot is generated by `nullAwayLibraryModels`
     * and merged with lower priority than the project source snapshot.
     */
    val libraryModels: Property<Boolean> =
        objects.property(Boolean::class.java).convention(true)

    /** Stub JAR produced by `nullAwayLibraryModels`. */
    val libraryModelsStubFile: RegularFileProperty = objects.fileProperty()

    /**
     * Cache directory for source-level NullAway stub JARs. Defaults to
     * `~/.xlint/nullaway-source-models` (resolved from `user.home`, with no
     * platform-specific `~` path).
     */
    val cacheDir: DirectoryProperty = objects.directoryProperty()

    /** Use the persistent source stub cache (default: true). */
    val useCache: Property<Boolean> = objects.property(Boolean::class.java).convention(true)

    /**
     * Recursively inspect resolved project dependencies; open-source
     * dependencies with a resolvable sources JAR are analyzed via
     * NullAwayAnnotator, while dependencies without sources fall back to the
     * existing bytecode JarInfer backend (default: true).
     */
    val dependencySourceAnalysis: Property<Boolean> =
        objects.property(Boolean::class.java).convention(true)

    /** Output directory for dependency source stub JARs. */
    val dependencySourceStubDir: DirectoryProperty = objects.directoryProperty()

    /**
     * Optional annotated stub JAR files from JDK/library/external-annotation
     * converters, supplied directly to KAA.
     */
    val libraryStubs: ConfigurableFileCollection = objects.fileCollection()

    companion object {
        const val DEFAULT_ANNOTATOR_VERSION = "1.3.19"
    }
}
