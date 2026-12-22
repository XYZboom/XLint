package io.github.xyzboom.xlint.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

/**
 * Runs NullAwayAnnotator on a disposable copy of the root project and leaves
 * the annotated compiled classes in the copy for [NullAwayStubTask].
 *
 * A copy is required because NullAwayAnnotator repeatedly invokes the target
 * build command and mutates Java sources in place. Running that nested build
 * against the live project would both rewrite the user's sources and contend
 * with the outer Gradle build for the project lock.
 */
abstract class NullAwayAnnotateTask : DefaultTask() {
    @get:Classpath
    abstract val annotatorClasspath: ConfigurableFileCollection

    @get:Input
    abstract val buildCommand: Property<String>

    /** Path of the plugin project relative to the root project (`""` for root). */
    @get:Input
    abstract val projectPathFromRoot: Property<String>

    @get:Input
    abstract val nullableAnnotation: Property<String>

    @get:Input
    abstract val initializer: Property<String>

    @get:Input
    abstract val suppressRemainingErrors: Property<Boolean>

    @get:Input
    abstract val suppressRemainingAnnotation: Property<String>

    @get:Input
    abstract val languageLevel: Property<String>

    @get:Internal
    abstract val rootProjectDir: DirectoryProperty

    @get:OutputDirectory
    abstract val workDir: DirectoryProperty

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @get:Input
    abstract val useCache: Property<Boolean>

    @get:Input
    abstract val cacheFingerprint: Property<String>

    /**
     * Java source files contributed by the selected Gradle JavaCompile task(s),
     * including generated sources configured by the build (for example AGP
     * generated BuildConfig/ViewBinding sources).
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val generatedSourceFiles: ConfigurableFileCollection

    /**
     * Build-generated JARs on the JavaCompile classpath (for example Android
     * `R.jar`). Copied into the disposable project alongside generated sources
     * so generated jar inputs are preserved for the nested annotating build.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val generatedJarFiles: ConfigurableFileCollection

    @get:InputFile
    @get:Optional
    abstract val kotlinSkeletonJar: RegularFileProperty

    @get:Input
    abstract val annotatorOutputPath: Property<String>

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun annotate() {
        val command = buildCommand.orNull?.trim().orEmpty()
        if (command.isEmpty()) {
            throw GradleException(
                "xlint.nullAwayAnnotator.buildCommand must be set when NullAwayAnnotator is enabled"
            )
        }
        val jar = NullAwayAnnotatorRunner.resolveAnnotatorJar(annotatorClasspath.files)
        val workRoot = workDir.get().asFile
        val projectRoot = rootProjectDir.get().asFile
        val generatedSources = generatedSourceFiles.files
        val generatedJars = generatedJarFiles.files
        val extraBuildInputs = (generatedSources + generatedJars).distinctBy { it.absolutePath }
        val rootPath = projectRoot.toPath().toAbsolutePath().normalize()
        for (file in extraBuildInputs) {
            if (!file.isFile) continue
            val path = file.toPath().toAbsolutePath().normalize()
            if (!path.startsWith(rootPath)) {
                logger.warn(
                    "XLint: generated build input outside project root is not copied: ${file.absolutePath}"
                )
            }
        }
        val cacheIdentity = if (useCache.get()) {
            NullAwayLocalGitIdentity.resolve(projectRoot.toPath())
        } else {
            null
        }
        if (cacheIdentity != null) {
            val cache = NullAwaySourceCache(cacheDir.get().asFile.toPath())
            val cachedStub = cache.lookup(cacheIdentity, cacheFingerprint.get())
            if (cachedStub != null) {
                logger.lifecycle(
                    "NullAwayAnnotator cache hit for ${cacheIdentity.source} @ ${cacheIdentity.commit}; " +
                        "skipping project copy and build command"
                )
                workRoot.deleteRecursively()
                workRoot.mkdirs()
                return
            }
            logger.lifecycle(
                "NullAwayAnnotator cache miss for ${cacheIdentity.source} @ ${cacheIdentity.commit}; " +
                    "running build command"
            )
        }
        NullAwayAnnotatorRunner.run(
            execOperations = execOperations,
            annotatorJar = jar,
            buildCommand = command,
            rootProjectDir = projectRoot,
            workRoot = workRoot,
            projectPathFromRoot = projectPathFromRoot.get(),
            nullableAnnotation = nullableAnnotation.get(),
            initializer = initializer.get(),
            suppressRemainingAnnotation = suppressRemainingAnnotation.get()
                .takeIf { suppressRemainingErrors.get() },
            languageLevel = languageLevel.get(),
            kotlinSkeletonJar = kotlinSkeletonJar.orNull?.asFile,
            extraSourceFiles = extraBuildInputs,
            annotatorOutputPath = annotatorOutputPath.get(),
        )
    }

    companion object {
        const val CLASS_RECORDS_FILE = "class_records.tsv"
        private val EXCLUDED_DIRECTORIES = setOf(
            ".gradle",
            ".git",
            ".kotlin",
            ".idea",
            "build",
        )
    }
}
