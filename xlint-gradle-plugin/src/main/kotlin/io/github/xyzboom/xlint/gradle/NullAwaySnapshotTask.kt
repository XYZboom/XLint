package io.github.xyzboom.xlint.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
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
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @get:Input
    abstract val useCache: Property<Boolean>

    @get:Input
    abstract val cacheFingerprint: Property<String>

    @get:Internal
    abstract val legacyCacheFingerprints: ListProperty<String>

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
            val cachedSnapshot = cache.lookup(identity, cacheFingerprint.get())
                ?: cache.migrateLegacy(
                    identity,
                    cacheFingerprint.get(),
                    legacyCacheFingerprints.getOrElse(emptyList()),
                )?.also {
                    logger.lifecycle(
                        "Migrated legacy NullAwayAnnotator snapshot cache for " +
                            "${identity.source} @ ${identity.commit}"
                    )
                }
            if (cachedSnapshot != null) {
                Files.copy(
                    cachedSnapshot,
                    output.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                logger.lifecycle(
                    "NullAwayAnnotator snapshot cache hit for ${identity.source} @ " +
                        "${identity.commit}; skipping conversion"
                )
                return
            }
        }
        val plan = NullAwaySnapshotPlanner.plan(
            classesDirs = classesDirs.files,
            rootProjectDir = projectRoot,
            workRoot = workDir.get().asFile,
            relativeProjectPath = projectPathFromRoot.get(),
        )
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
        if (cacheContext != null && output.isFile) {
            val (identity, cache) = cacheContext
            val snapshotJson = output.readText()
            cache.store(identity, cacheFingerprint.get(), snapshotJson)
            logger.lifecycle(
                "Stored NullAwayAnnotator snapshot cache for ${identity.source} @ " +
                    "${identity.commit}: ${cache.entryDir(identity, cacheFingerprint.get())}"
            )
        }
    }
}
