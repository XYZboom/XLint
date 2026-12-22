package io.github.xyzboom.xlint.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

/**
 * Generates an annotated stub JAR from NullAway's library models and SDK annotations
 * (`jspecify-jdk.astubx` and `DefaultLibraryModels`) without touching user
 * sources. The stub JAR is passed directly to KAA.
 */
@CacheableTask
abstract class NullAwayLibraryModelsTask : DefaultTask() {
    @get:Classpath
    abstract val toolClasspath: ConfigurableFileCollection

    /**
     * Additional classpath used only to resolve library-model owner classes
     * (Android SDK, AndroidX/Support AARs). Kept separate from [toolClasspath]
     * so project dependencies cannot shadow the converter's own tool classpath.
     */
    @get:Classpath
    abstract val lookupClasspath: ConfigurableFileCollection

    @get:Input
    abstract val javaVersion: Property<String>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun convert() {
        val output = outputFile.get().asFile
        output.parentFile?.mkdirs()
        execOperations.javaexec { spec ->
            spec.setClasspath(toolClasspath)
            spec.mainClass.set(NullAwayGradleSupport.LIBRARY_MODELS_CONVERTER_MAIN_CLASS)
            spec.args(output.absolutePath)
            val lookupFiles = lookupClasspath.files.filter { it.isFile }.sortedBy { it.absolutePath }
            if (lookupFiles.isNotEmpty()) {
                spec.args("--lookup-classpath", lookupFiles.joinToString(File.pathSeparator) { it.absolutePath })
            }
            // DefaultLibraryModels reads its static tables lazily, and NullAway
            // touches javac classes while classifying model signatures.
            spec.jvmArgs("--add-exports", "jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED")
        }
    }
}
