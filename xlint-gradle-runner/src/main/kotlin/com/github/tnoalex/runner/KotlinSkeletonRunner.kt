package com.github.tnoalex.runner

import com.github.tnoalex.specs.KotlinCompilerSpec
import io.github.xyzboom.xlint.skeleton.KotlinDeclarationSkeletonGenerator
import java.io.File
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Standalone entry point for generating a Java-consumable Kotlin declaration
 * skeleton. The Gradle plugin runs this in the runner tool JVM (which already
 * contains KAA) before mixed Java/Kotlin NullAway analysis.
 */
object KotlinSkeletonRunner {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val options = parseArgs(args)
            val sources = options.sources
            if (sources.isEmpty()) {
                error("At least one --source boundary is required")
            }
            val output = options.output ?: error("--output is required")
            val compilerSpec = KotlinCompilerSpec(
                srcPath = sources.first(),
                classpath = options.classpath,
                jdkHome = options.jdkHome ?: Path.of(System.getProperty("java.home")),
                apiVersion = options.apiVersion,
                languageVersion = options.languageVersion,
                jvmTarget = options.jvmTarget,
                kotlinStdLibPath = options.kotlinStdLib ?: defaultKotlinStdLibPath(),
                disableCompilerLog = true,
            )
            val result = KotlinDeclarationSkeletonGenerator.generate(
                compilerSpec = compilerSpec,
                outputJar = output,
                additionalSourceRoots = sources.drop(1),
            )
            println(
                "XLint Kotlin skeleton: ${result.classCount} classes, " +
                    "${result.methodCount} methods, ${result.fieldCount} fields -> ${result.outputJar}"
            )
            exitProcess(0)
        } catch (t: Throwable) {
            t.printStackTrace()
            exitProcess(1)
        }
    }

    private data class Options(
        val sources: List<Path> = emptyList(),
        val classpath: List<Path> = emptyList(),
        val output: Path? = null,
        val jdkHome: Path? = null,
        val kotlinStdLib: Path? = null,
        val apiVersion: String = "2.3",
        val languageVersion: String = "2.3",
        val jvmTarget: String = "1.8",
    )

    private fun parseArgs(args: Array<String>): Options {
        val sources = ArrayList<Path>()
        val classpath = ArrayList<Path>()
        var output: Path? = null
        var jdkHome: Path? = null
        var kotlinStdLib: Path? = null
        var apiVersion = "2.3"
        var languageVersion = "2.3"
        var jvmTarget = "1.8"
        var index = 0
        while (index < args.size) {
            val arg = args[index++]
            fun nextValue(): String = args.getOrNull(index++)
                ?: error("Missing value for $arg")
            when (arg) {
                "--source" -> sources.add(Path.of(nextValue()))
                "--classpath" -> {
                    val raw = nextValue()
                    if (raw.isNotBlank()) {
                        raw.split(File.pathSeparatorChar)
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .forEach { classpath.add(Path.of(it)) }
                    }
                }
                "--output" -> output = Path.of(nextValue())
                "--jdk-home" -> jdkHome = Path.of(nextValue())
                "--kotlin-stdlib" -> kotlinStdLib = Path.of(nextValue())
                "--api-version" -> apiVersion = nextValue()
                "--language-version" -> languageVersion = nextValue()
                "--jvm-target" -> jvmTarget = nextValue()
                else -> error("Unknown argument: $arg")
            }
        }
        return Options(
            sources = sources,
            classpath = classpath,
            output = output,
            jdkHome = jdkHome,
            kotlinStdLib = kotlinStdLib,
            apiVersion = apiVersion,
            languageVersion = languageVersion,
            jvmTarget = jvmTarget,
        )
    }

    private fun defaultKotlinStdLibPath(): Path {
        val location = CharRange::class.java.protectionDomain?.codeSource?.location
            ?: error("Unable to locate kotlin-stdlib on the XLint runtime classpath")
        return Path.of(location.toURI())
    }
}
