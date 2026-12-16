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
    /** Enables the `nullAwayAnnotate` and `nullAwaySnapshot` tasks. */
    val enabled: Property<Boolean> = objects.property(Boolean::class.java).convention(false)

    /** NullAwayAnnotator (`annotator-core`) version resolved from repositories. */
    val version: Property<String> = objects.property(String::class.java).convention("1.3.15")

    /**
     * Build command that compiles the target project with NullAway and
     * AnnotatorScanner enabled. It is executed from the copied project's
     * directory, so relative wrapper paths such as `./gradlew compileJava` work
     * for single-project builds.
     */
    val buildCommand: Property<String> = objects.property(String::class.java)

    /** Root output directory; defaults to `build/nullaway-annotator`. */
    val outputDir: DirectoryProperty = objects.directoryProperty()

    /** Snapshot JSON file consumed by the `nullaway` backend. */
    val snapshotFile: RegularFileProperty = objects.fileProperty()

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

    /** Annotation class passed to Annotator as `-i`. */
    val initializer: Property<String> =
        objects.property(String::class.java).convention("com.uber.nullaway.annotations.Initializer")

    /** Annotation used to suppress remaining errors; passed as `-sre`. */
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
     * Optional XAP snapshot files from JDK/library/external-annotation
     * converters. They are merged into the Gradle-only `nullaway` backend with
     * lower priority than the project source snapshot.
     */
    val librarySnapshots: ConfigurableFileCollection = objects.fileCollection()
}
