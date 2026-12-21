package com.github.tnoalex.runner

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.system.exitProcess

/**
 * Disposable-copy runner for NullAwayAnnotator. Build tools provide the
 * project root and a nested build command; this runner copies the project,
 * configures the annotator paths and invokes the annotator JAR in that copy.
 */
object NullAwayAnnotateRunner {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val options = parseArgs(args)
            run(options)
            exitProcess(0)
        } catch (t: Throwable) {
            t.printStackTrace()
            exitProcess(1)
        }
    }

    internal data class Options(
        val annotatorJar: File,
        val buildCommand: String,
        val rootProjectDir: File,
        val workRoot: File,
        val projectPathFromRoot: String = "",
        val nullableAnnotation: String = "javax.annotation.Nullable",
        val initializer: String = "com.uber.nullaway.annotations.Initializer",
        val suppressRemainingAnnotation: String? = null,
        val languageLevel: String = "17",
        val annotatorOutputDirRelative: String = "build/nullaway-annotator/annotator",
        val kotlinSkeletonJar: File? = null,
    )

    internal fun run(options: Options) {
        require(options.annotatorJar.isFile) {
            "NullAwayAnnotator JAR not found: ${options.annotatorJar.absolutePath}"
        }
        val workRoot = options.workRoot
        workRoot.deleteRecursively()
        workRoot.mkdirs()
        copyDirectory(options.rootProjectDir, workRoot)
        val relativeProject = options.projectPathFromRoot.trim().trim('/', '\\')
        val copiedProjectDir = if (relativeProject.isEmpty()) workRoot else File(workRoot, relativeProject)
        check(copiedProjectDir.isDirectory) {
            "Copied project directory does not exist: ${copiedProjectDir.absolutePath}"
        }
        val annotatorOutDir = File(copiedProjectDir, options.annotatorOutputDirRelative)
        annotatorOutDir.deleteRecursively()
        annotatorOutDir.mkdirs()
        val nullawayConfig = File(annotatorOutDir, "nullaway.xml")
        val scannerConfig = File(annotatorOutDir, "scanner.xml")
        val pathsFile = File(annotatorOutDir, "paths.tsv")
        pathsFile.writeText("${nullawayConfig.absolutePath}\t${scannerConfig.absolutePath}\n")

        val commandLine = annotatorCommandLine(
            javaExecutable = File(System.getProperty("java.home"), "bin/java").absolutePath,
            annotatorJar = options.annotatorJar,
            copiedProjectDir = copiedProjectDir,
            buildCommand = options.buildCommand,
            annotatorOutDir = annotatorOutDir,
            pathsFile = pathsFile,
            nullableAnnotation = options.nullableAnnotation,
            initializer = options.initializer,
            suppressRemainingAnnotation = options.suppressRemainingAnnotation,
            languageLevel = options.languageLevel,
        )
        val builder = ProcessBuilder(commandLine)
            .directory(workRoot)
            .inheritIO()
        if (options.kotlinSkeletonJar?.isFile == true && looksLikeGradleCommand(options.buildCommand)) {
            prepareGradleUserHomeWithSkeleton(workRoot, options.kotlinSkeletonJar)?.let { gradleHome ->
                builder.environment()["GRADLE_USER_HOME"] = gradleHome.absolutePath
            }
        }
        val exitCode = builder.start().waitFor()
        check(exitCode == 0) { "NullAwayAnnotator exited with code $exitCode" }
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
    ): List<String> {
        val escapedWorkDir = copiedProjectDir.absolutePath.replace("'", "'\\''")
        return buildList {
            add(javaExecutable)
            add("-jar")
            add(annotatorJar.absolutePath)
            add("-bc")
            add("cd '$escapedWorkDir' && $buildCommand")
            add("-d")
            add(annotatorOutDir.absolutePath)
            add("-n")
            add(nullableAnnotation)
            add("-cp")
            add(pathsFile.absolutePath)
            add("-cn")
            add("NULLAWAY")
            add("-i")
            add(initializer)
            if (!suppressRemainingAnnotation.isNullOrBlank()) {
                add("-sre")
                add(suppressRemainingAnnotation)
            }
            add("-ll")
            add(languageLevel)
        }
    }

    private fun parseArgs(args: Array<String>): Options {
        var annotatorJar: File? = null
        var buildCommand: String? = null
        var rootProjectDir: File? = null
        var workRoot: File? = null
        var projectPathFromRoot = ""
        var nullableAnnotation = "javax.annotation.Nullable"
        var initializer = "com.uber.nullaway.annotations.Initializer"
        var suppressRemainingAnnotation: String? = null
        var languageLevel = "17"
        var annotatorOutputDir = "build/nullaway-annotator/annotator"
        var kotlinSkeletonJar: File? = null
        var index = 0
        while (index < args.size) {
            val arg = args[index++]
            fun next(): String = args.getOrNull(index++)
                ?: error("Missing value for $arg")
            when (arg) {
                "--annotator-jar" -> annotatorJar = File(next())
                "--build-command" -> buildCommand = next()
                "--root-project-dir" -> rootProjectDir = File(next())
                "--work-root" -> workRoot = File(next())
                "--project-path-from-root" -> projectPathFromRoot = next()
                "--nullable-annotation" -> nullableAnnotation = next()
                "--initializer" -> initializer = next()
                "--suppress-remaining-annotation" -> suppressRemainingAnnotation = next()
                "--language-level" -> languageLevel = next()
                "--annotator-output-dir" -> annotatorOutputDir = next()
                "--kotlin-skeleton-jar" -> kotlinSkeletonJar = File(next())
                else -> error("Unknown argument: $arg")
            }
        }
        return Options(
            annotatorJar = annotatorJar ?: error("--annotator-jar is required"),
            buildCommand = buildCommand ?: error("--build-command is required"),
            rootProjectDir = rootProjectDir ?: error("--root-project-dir is required"),
            workRoot = workRoot ?: error("--work-root is required"),
            projectPathFromRoot = projectPathFromRoot,
            nullableAnnotation = nullableAnnotation,
            initializer = initializer,
            suppressRemainingAnnotation = suppressRemainingAnnotation,
            languageLevel = languageLevel,
            annotatorOutputDirRelative = annotatorOutputDir,
            kotlinSkeletonJar = kotlinSkeletonJar,
        )
    }

    private fun looksLikeGradleCommand(command: String): Boolean =
        Regex("(^|[\\s/])gradlew?(\\s|$|\\.bat)").containsMatchIn(command)

    private fun prepareGradleUserHomeWithSkeleton(workRoot: File, skeletonJar: File): File? {
        val realHome = System.getenv("GRADLE_USER_HOME")?.takeIf { it.isNotBlank() }?.let(::File)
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
            runCatching { Files.createSymbolicLink(link.toPath(), child.toPath()) }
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

    private fun copyDirectory(source: File, target: File) {
        val excludedTarget = target.toPath().toAbsolutePath().normalize()
        copyDirectory(source, target, excludedTarget)
    }

    private fun copyDirectory(source: File, target: File, excludedTarget: java.nio.file.Path) {
        val children = source.listFiles()
            ?: error("Unable to list directory for project copy: ${source.absolutePath}")
        for (child in children) {
            if (child.name in EXCLUDED_DIRECTORIES) continue
            val childPath = child.toPath().toAbsolutePath().normalize()
            if (childPath.startsWith(excludedTarget)) continue
            val destination = File(target, child.name)
            if (child.isDirectory) {
                destination.mkdirs()
                copyDirectory(child, destination, excludedTarget)
            } else if (child.isFile) {
                destination.parentFile?.mkdirs()
                Files.copy(
                    child.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.COPY_ATTRIBUTES,
                )
            }
        }
    }

    private val EXCLUDED_DIRECTORIES = setOf(
        ".gradle", ".git", ".kotlin", ".idea", "build", "target",
    )
}
