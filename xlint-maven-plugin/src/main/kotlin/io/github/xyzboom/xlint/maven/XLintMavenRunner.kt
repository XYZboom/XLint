package io.github.xyzboom.xlint.maven

import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.plugin.descriptor.PluginDescriptor
import org.apache.maven.plugin.logging.Log
import java.io.File
import java.util.jar.JarFile

/** Resolves the shared XLint runner and executes commands in an isolated JVM. */
internal class XLintMavenRunner(
    private val plugin: PluginDescriptor?,
    private val runnerJar: File?,
    private val javaHome: File?,
    private val maxHeap: String?,
) {
    fun buildConfigCommand(configFile: File): List<String> {
        val runner = resolveRunnerJar()
        val artifacts = pluginArtifactFiles()
        return buildList {
            addAll(javaCommandPrefix())
            if (hasMainClass(runner)) {
                add("-jar")
                add(runner.absolutePath)
            } else {
                add("-cp")
                add(classpath(runner, artifacts))
                add(XLINT_RUNNER_MAIN_CLASS)
            }
            add(configFile.absolutePath)
        }
    }

    fun buildToolCommand(mainClass: String, args: List<String>): List<String> {
        val runner = resolveRunnerJar()
        val artifacts = pluginArtifactFiles()
        return buildList {
            addAll(javaCommandPrefix())
            add("--add-exports")
            add("jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED")
            add("-cp")
            add(classpath(runner, artifacts))
            add(mainClass)
            addAll(args)
        }
    }

    fun execute(
        command: List<String>,
        workDir: File,
        log: Log,
        logPrefix: String,
        environment: Map<String, String> = emptyMap(),
    ) {
        val process = ProcessBuilder(command)
            .directory(workDir)
            .redirectErrorStream(true)
            .also { builder -> builder.environment().putAll(environment) }
            .start()
        process.inputStream.bufferedReader().use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                log.info("[$logPrefix] $line")
            }
        }
        val exitCode = process.waitFor()
        if (exitCode != 0) {
            throw MojoFailureException("XLint command failed with exit code $exitCode")
        }
    }

    private fun javaCommandPrefix(): List<String> = buildList {
        add((javaHome ?: File(System.getProperty("java.home"))).resolve("bin/java").absolutePath)
        maxHeap?.takeIf { it.isNotBlank() }?.let { add("-Xmx$it") }
    }

    private fun resolveRunnerJar(): File {
        val explicit = runnerJar
            ?: System.getProperty("xlint.runner.jar")?.takeIf { it.isNotBlank() }?.let(::File)
            ?: System.getenv("XLINT_RUNNER_JAR")?.takeIf { it.isNotBlank() }?.let(::File)
        val pluginArtifact = plugin?.artifacts.orEmpty()
            .firstOrNull { it.artifactId == "xlint-runner" }
        val resolved = explicit ?: pluginArtifact?.file
            ?: throw MojoExecutionException(
                "XLint runner is not configured. Add the io.github.xyzboom:xlint-runner plugin dependency, " +
                    "set <runnerJar>, -Dxlint.runner.jar=/path/to/xlint-runner.jar, or XLINT_RUNNER_JAR."
            )
        if (!resolved.isFile) {
            throw MojoExecutionException("XLint runner JAR not found: ${resolved.absolutePath}")
        }
        return resolved
    }

    private fun pluginArtifactFiles(): List<File> =
        plugin?.artifacts.orEmpty().map { it.file }.filter { it.isFile }

    private fun classpath(runner: File, artifacts: List<File>): String =
        (listOf(runner) + artifacts)
            .distinctBy { it.absolutePath }
            .joinToString(File.pathSeparator) { it.absolutePath }

    private fun hasMainClass(jar: File): Boolean = runCatching {
        JarFile(jar).use { it.manifest?.mainAttributes?.getValue("Main-Class")?.isNotBlank() == true }
    }.getOrDefault(false)

    companion object {
        const val XLINT_RUNNER_MAIN_CLASS = "com.github.tnoalex.runner.XLintRunner"
        const val RUN_CONFIG_ENV = "XLINT_RUN_CONFIG"
    }
}
