package io.github.xyzboom.xlint.gradle

import org.gradle.api.GradleException
import org.gradle.process.ExecOperations
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Shared NullAwayAnnotator invocation logic used by the project source
 * pipeline and dependency source pipeline.
 */
internal object NullAwayAnnotatorRunner {
    fun resolveAnnotatorJar(classpath: Collection<File>): File {
        val jars = classpath.filter { it.isFile && it.name.endsWith(".jar") }
        return jars.firstOrNull { it.name.startsWith("annotator-core") }
            ?: throw GradleException(
                "Could not resolve NullAwayAnnotator (edu.ucr.cs.riple.annotator:annotator-core); " +
                    "resolved jars: ${jars.joinToString { it.name }.ifEmpty { "<none>" }}; " +
                    "check repositories and xlint.nullAwayAnnotator.version"
            )
    }

    fun run(
        execOperations: ExecOperations,
        annotatorJar: File,
        buildCommand: String,
        rootProjectDir: File,
        workRoot: File,
        projectPathFromRoot: String,
        nullableAnnotation: String,
        initializer: String,
        suppressRemainingAnnotation: String?,
        languageLevel: String,
        kotlinSkeletonJar: File? = null,
        extraSourceFiles: Collection<File> = emptyList(),
        annotatorOutputPath: String,
    ) {
        workRoot.deleteRecursively()
        workRoot.mkdirs()
        copyDirectory(rootProjectDir, workRoot, extraSourceFiles)

        val relativeProject = projectPathFromRoot.trim().trim('/', '\\')
        val copiedProjectDir = if (relativeProject.isEmpty()) workRoot else File(workRoot, relativeProject)
        if (!copiedProjectDir.isDirectory) {
            throw GradleException("Copied project directory does not exist: ${copiedProjectDir.absolutePath}")
        }

        // NullAwayAnnotator requires an empty output directory; paths.tsv belongs there too.
        val annotatorOutDir = resolveAnnotatorOutputDir(copiedProjectDir, workRoot, annotatorOutputPath)
        annotatorOutDir.deleteRecursively()
        annotatorOutDir.mkdirs()
        val nullawayConfig = File(annotatorOutDir, "nullaway.xml")
        val scannerConfig = File(annotatorOutDir, "scanner.xml")
        val pathsFile = File(annotatorOutDir, "paths.tsv")
        pathsFile.writeText("${nullawayConfig.absolutePath}\t${scannerConfig.absolutePath}\n")

        val commandLine = annotatorCommandLine(
            javaExecutable = File(System.getProperty("java.home"), "bin/java").absolutePath,
            annotatorJar = annotatorJar,
            copiedProjectDir = copiedProjectDir,
            buildCommand = buildCommand,
            annotatorOutDir = annotatorOutDir,
            pathsFile = pathsFile,
            nullableAnnotation = nullableAnnotation,
            initializer = initializer,
            suppressRemainingAnnotation = suppressRemainingAnnotation,
            languageLevel = languageLevel,
        )
        execOperations.exec { spec ->
            spec.commandLine(commandLine)
            spec.workingDir(workRoot)
            spec.isIgnoreExitValue = false
            if (kotlinSkeletonJar?.isFile == true && looksLikeGradleCommand(buildCommand)) {
                prepareGradleUserHomeWithSkeleton(workRoot, kotlinSkeletonJar)?.let { gradleHome ->
                    spec.environment("GRADLE_USER_HOME", gradleHome.absolutePath)
                }
            }
        }
    }

    internal fun resolveAnnotatorOutputDir(
        copiedProjectDir: File,
        workRoot: File,
        annotatorOutputPath: String,
    ): File {
        val raw = File(annotatorOutputPath)
        val candidate = if (raw.isAbsolute) raw else File(copiedProjectDir, annotatorOutputPath)
        val normalized = candidate.toPath().toAbsolutePath().normalize()
        val workRootPath = workRoot.toPath().toAbsolutePath().normalize()
        if (!normalized.startsWith(workRootPath)) {
            throw GradleException(
                "XLint annotator output directory must stay inside the disposable work root: " +
                    "$normalized (work root: $workRootPath)"
            )
        }
        return normalized.toFile()
    }

    internal fun annotatorCommandLine(
        javaExecutable: String,
        annotatorJar: File,
        copiedProjectDir: File,
        buildCommand: String,
        annotatorOutDir: File,
        pathsFile: File,
        nullableAnnotation: String,
        initializer: String,
        suppressRemainingAnnotation: String?,
        languageLevel: String,
    ): MutableList<String> {
        val escapedWorkDir = copiedProjectDir.absolutePath.replace("'", "'\\''")
        val commandLine = mutableListOf(
            javaExecutable,
            "-jar",
            annotatorJar.absolutePath,
            "-bc",
            "cd '$escapedWorkDir' && $buildCommand",
            "-d",
            annotatorOutDir.absolutePath,
            "-n",
            nullableAnnotation,
            "-cp",
            pathsFile.absolutePath,
            "-cn",
            "NULLAWAY",
            "-i",
            initializer,
        )
        if (!suppressRemainingAnnotation.isNullOrBlank()) {
            commandLine.add("-sre")
            commandLine.add(suppressRemainingAnnotation)
        }
        commandLine.add("-ll")
        commandLine.add(languageLevel)
        return commandLine
    }

    private fun looksLikeGradleCommand(command: String): Boolean {
        return Regex("(^|[\\s/])gradlew?(\\s|$|\\.bat)").containsMatchIn(command)
    }

    /**
     * Build a disposable GRADLE_USER_HOME whose init script puts the Kotlin
     * declaration skeleton on every JavaCompile classpath. Existing Gradle
     * caches/wrapper are symlinked read-only from the real Gradle user home so
     * the copied project can use them without touching user configuration.
     */
    internal fun prepareGradleUserHomeWithSkeleton(workRoot: File, skeletonJar: File): File? {
        val realHome = System.getenv("GRADLE_USER_HOME")?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?: File(System.getProperty("user.home"), ".gradle")
        if (!realHome.isDirectory) return null
        val tempHome = File(workRoot, ".xlint-gradle-user-home")
        val initDir = File(tempHome, "init.d")
        initDir.mkdirs()
        val reusable = setOf("caches", "wrapper", "jdks", "native", "kotlin-profile")
        realHome.listFiles()?.forEach { child ->
            if (child.name !in reusable) return@forEach
            val link = File(tempHome, child.name)
            if (link.exists() || Files.isSymbolicLink(link.toPath())) return@forEach
            try {
                Files.createSymbolicLink(link.toPath(), child.toPath())
            } catch (_: Throwable) {
                // If symlinks are unavailable, still allow Gradle to initialize
                // the disposable home; the caller may fall back to normal build.
            }
        }
        val initScript = File(initDir, "00-xlint-kotlin-skeleton.gradle")
        val escaped = skeletonJar.absolutePath.replace("\\", "\\\\").replace("'", "\\'")
        initScript.writeText(
            """
            gradle.projectsEvaluated {
                gradle.rootProject.allprojects { p ->
                    p.tasks.withType(org.gradle.api.tasks.compile.JavaCompile).configureEach { t ->
                        t.classpath = p.files('$escaped') + t.classpath
                    }
                }
            }
            """.trimIndent() + "\n"
        )
        return tempHome
    }

    fun copyDirectory(
        source: File,
        target: File,
        extraSourceFiles: Collection<File> = emptyList(),
    ) {
        val excludedTarget = target.toPath().toAbsolutePath().normalize()
        copyDirectoryContents(source, target, excludedTarget)
        copyAdditionalSourceFiles(source, target, extraSourceFiles)
    }

    private fun copyDirectoryContents(source: File, target: File, excludedTarget: java.nio.file.Path) {
        val children = source.listFiles()
            ?: throw GradleException("Unable to list directory for project copy: ${source.absolutePath}")
        for (child in children) {
            if (child.name in EXCLUDED_DIRECTORIES) continue
            val childPath = child.toPath().toAbsolutePath().normalize()
            if (childPath.startsWith(excludedTarget)) continue
            val destination = File(target, child.name)
            if (child.isDirectory) {
                destination.mkdirs()
                copyDirectoryContents(child, destination, excludedTarget)
            } else if (child.isFile) {
                destination.parentFile?.mkdirs()
                try {
                    Files.copy(
                        child.toPath(),
                        destination.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.COPY_ATTRIBUTES,
                    )
                } catch (e: Exception) {
                    throw GradleException(
                        "Unable to copy ${child.absolutePath} to ${destination.absolutePath}",
                        e,
                    )
                }
            }
        }
    }

    private fun copyAdditionalSourceFiles(
        sourceRoot: File,
        targetRoot: File,
        extraSourceFiles: Collection<File>,
    ) {
        val sourceRootPath = sourceRoot.toPath().toAbsolutePath().normalize()
        for (file in extraSourceFiles) {
            if (!file.isFile) continue
            val absolute = file.toPath().toAbsolutePath().normalize()
            if (!absolute.startsWith(sourceRootPath)) continue
            val destination = targetRoot.toPath().resolve(sourceRootPath.relativize(absolute)).toFile()
            destination.parentFile?.mkdirs()
            try {
                Files.copy(
                    file.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.COPY_ATTRIBUTES,
                )
            } catch (e: Exception) {
                throw GradleException(
                    "Unable to copy additional source ${file.absolutePath} to ${destination.absolutePath}",
                    e,
                )
            }
        }
    }

    private val EXCLUDED_DIRECTORIES = setOf(
        ".gradle",
        ".git",
        ".kotlin",
        ".idea",
        "build",
    )
}
