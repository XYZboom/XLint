package io.github.xyzboom.xlint.gradle

import org.gradle.api.file.DirectoryProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import javax.inject.Inject

/** Configures XLint console diagnostics and exported report formats. */
abstract class XLintReportExtension @Inject constructor(objects: ObjectFactory) {
    /** Print one diagnostic line per issue to the Gradle task output. */
    val console: Property<Boolean> = objects.property(Boolean::class.java).convention(true)

    /** Write a JSON report. */
    val json: Property<Boolean> = objects.property(Boolean::class.java).convention(false)

    /** Write an XML report. */
    val xml: Property<Boolean> = objects.property(Boolean::class.java).convention(false)

    /** Write an HTML report. */
    val html: Property<Boolean> = objects.property(Boolean::class.java).convention(false)

    /** Write a plain-text report. */
    val text: Property<Boolean> = objects.property(Boolean::class.java).convention(false)

    /** Directory receiving report files. Defaults to `build/reports/xlint`. */
    val outputDir: DirectoryProperty = objects.directoryProperty()

    internal fun selectedFormats(): List<String> = buildList {
        if (json.get()) add("JSON")
        if (xml.get()) add("XML")
        if (html.get()) add("HTML")
        if (text.get()) add("TEXT")
    }
}
