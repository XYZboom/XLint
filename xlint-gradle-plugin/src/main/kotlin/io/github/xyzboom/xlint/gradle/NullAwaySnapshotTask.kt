package io.github.xyzboom.xlint.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

/**
 * Converts NullAwayAnnotator output in the disposable work copy into an XAP
 * nullability snapshot. Inputs are declared explicitly so changes to inferred
 * annotations or scanner metadata cannot reuse a stale snapshot.
 */
abstract class NullAwaySnapshotTask : DefaultTask() {
    @get:Classpath
    abstract val toolClasspath: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classesDirs: ConfigurableFileCollection

    @get:Internal
    abstract val rootProjectDir: DirectoryProperty

    @get:Input
    abstract val projectPathFromRoot: Property<String>

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val workDir: DirectoryProperty

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun convert() {
        val plan = NullAwaySnapshotPlanner.plan(
            classesDirs = classesDirs.files,
            rootProjectDir = rootProjectDir.get().asFile,
            workRoot = workDir.get().asFile,
            relativeProjectPath = projectPathFromRoot.get(),
        )
        val output = outputFile.get().asFile
        output.parentFile?.mkdirs()
        val args = mutableListOf(
            output.absolutePath,
            "--analyzed-classes",
            plan.classRecords.absolutePath,
        )
        args += plan.classDirs.map { it.absolutePath }
        execOperations.javaexec { spec ->
            spec.setClasspath(toolClasspath)
            spec.mainClass.set(NullAwayGradleSupport.SNAPSHOT_CONVERTER_MAIN_CLASS)
            spec.args(args)
        }
    }
}
