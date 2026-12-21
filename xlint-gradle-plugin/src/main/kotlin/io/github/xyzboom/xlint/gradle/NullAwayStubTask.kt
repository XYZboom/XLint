package io.github.xyzboom.xlint.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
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
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject

/**
 * Converts NullAwayAnnotator output in the disposable work copy into an annotated
 * stub JAR. Inputs are declared explicitly so changes to inferred
 * annotations or scanner metadata cannot reuse a stale stub.
 */
@CacheableTask
abstract class NullAwayStubTask : DefaultTask() {
    @get:Classpath
    abstract val toolClasspath: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classesDirs: ConfigurableFileCollection

    @get:Internal
    abstract val rootProjectDir: DirectoryProperty

    @get:Input
    abstract val projectPathFromRoot: Property<String>

    @get:Input
    abstract val annotatorOutputPath: Property<String>

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val workDir: DirectoryProperty

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @get:Input
    abstract val useCache: Property<Boolean>

    @get:Input
    abstract val cacheFingerprint: Property<String>

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun convert() {
        val projectRoot = rootProjectDir.get().asFile
        val cacheIdentity = if (useCache.get()) {
            NullAwayLocalGitIdentity.resolve(projectRoot.toPath())
        } else {
            null
        }
        val output = outputFile.get().asFile
        output.parentFile?.mkdirs()
        val cacheContext = cacheIdentity?.let {
            it to NullAwaySourceCache(cacheDir.get().asFile.toPath())
        }
        if (cacheContext != null) {
            val (identity, cache) = cacheContext
            val cachedStub = cache.lookup(identity, cacheFingerprint.get())
            if (cachedStub != null) {
                Files.copy(
                    cachedStub,
                    output.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                logger.lifecycle(
                    "NullAwayAnnotator stub cache hit for ${identity.source} @ " +
                        "${identity.commit}; skipping conversion"
                )
                return
            }
        }
        val plan = NullAwayStubPlanner.plan(
            classesDirs = classesDirs.files,
            rootProjectDir = projectRoot,
            workRoot = workDir.get().asFile,
            relativeProjectPath = projectPathFromRoot.get(),
            annotatorOutputPath = annotatorOutputPath.get(),
        )
        val args = mutableListOf(output.absolutePath)
        args += plan.classDirs.map { it.absolutePath }
        execOperations.javaexec { spec ->
            spec.setClasspath(toolClasspath)
            spec.mainClass.set(NullAwayGradleSupport.STUB_CONVERTER_MAIN_CLASS)
            spec.args(args)
        }
        if (cacheContext != null && output.isFile) {
            val (identity, cache) = cacheContext
            val artifact = output.readBytes()
            cache.store(identity, cacheFingerprint.get(), artifact)
            logger.lifecycle(
                "Stored NullAwayAnnotator stub cache for ${identity.source} @ " +
                    "${identity.commit}: ${cache.entryDir(identity, cacheFingerprint.get())}"
            )
        }
    }
}
