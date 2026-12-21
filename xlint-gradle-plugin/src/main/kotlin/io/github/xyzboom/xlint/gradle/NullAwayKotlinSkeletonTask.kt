package io.github.xyzboom.xlint.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

/**
 * Generates a Java-consumable Kotlin declaration skeleton JAR using KAA.
 *
 * Mixed Java/Kotlin projects need Kotlin declarations on the Java compilation
 * classpath before NullAway analyzes Java source. This task runs in the XLint
 * runner JVM (which already has KAA) and leaves the skeleton JAR for the
 * NullAwayAnnotator pipeline.
 */
@CacheableTask
abstract class NullAwayKotlinSkeletonTask : DefaultTask() {
    @get:Classpath
    abstract val toolClasspath: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDirs: ConfigurableFileCollection

    /**
     * Resolved lazily at execution time. Android/Gradle classpaths contain
     * generated outputs (R.jar, compiled classes) whose producing tasks are
     * not dependencies of this declaration-only task; treating them as task
     * inputs triggers Gradle implicit-dependency validation failures.
     */
    @get:Internal
    abstract val compileClasspath: ConfigurableFileCollection

    @get:Input
    abstract val apiVersion: Property<String>

    @get:Input
    abstract val languageVersion: Property<String>

    @get:Input
    abstract val jvmTarget: Property<String>

    @get:Internal
    abstract val jdkHome: Property<String>

    @get:Input
    abstract val compileClasspathFingerprint: Property<String>

    @get:Input
    abstract val jdkHomeFingerprint: Property<String>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun generate() {
        val sources = sourceDirs.files
            .filter { it.exists() && it.isDirectory }
            .sortedBy { it.absolutePath }
        if (sources.isEmpty()) {
            throw GradleException(
                "No existing Kotlin/Java source directories configured for nullAwayKotlinSkeleton"
            )
        }
        val output = outputFile.get().asFile
        output.parentFile?.mkdirs()
        val args = ArrayList<String>()
        for (source in sources) {
            args += "--source"
            args += source.absolutePath
        }
        args += "--classpath"
        args += compileClasspath.files
            .filter { it.exists() }
            .sortedBy { it.absolutePath }
            .joinToString(File.pathSeparator) { it.absolutePath }
        args += "--output"
        args += output.absolutePath
        jdkHome.orNull?.takeIf { it.isNotBlank() }?.let {
            args += "--jdk-home"
            args += it
        }
        args += "--api-version"
        args += apiVersion.get()
        args += "--language-version"
        args += languageVersion.get()
        args += "--jvm-target"
        args += jvmTarget.get()
        execOperations.javaexec { spec ->
            spec.setClasspath(toolClasspath)
            spec.mainClass.set(MAIN_CLASS)
            spec.args(args)
        }
        if (!output.isFile) {
            throw GradleException(
                "Kotlin skeleton generator did not produce expected output: ${output.absolutePath}"
            )
        }
    }

    companion object {
        const val MAIN_CLASS = "com.github.tnoalex.runner.KotlinSkeletonRunner"
    }
}
