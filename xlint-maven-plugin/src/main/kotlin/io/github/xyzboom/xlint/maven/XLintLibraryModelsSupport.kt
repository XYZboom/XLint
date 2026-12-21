package io.github.xyzboom.xlint.maven

import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.plugin.logging.Log
import java.io.File

/** Shared entry point for the NullAway curated library-models stub converter. */
internal object XLintLibraryModelsSupport {
    private const val CONVERTER_MAIN_CLASS =
        "com.github.tnoalex.runner.NullAwayLibraryModelsConverter"

    fun defaultOutput(buildDir: File): File =
        File(buildDir, "nullaway-annotator/library-models-stub.jar")

    fun generate(
        runner: XLintMavenRunner,
        output: File,
        workDir: File,
        log: Log,
        lookupClasspath: List<File> = emptyList(),
        jspecifyJdkAstubx: File? = null,
        skipJSpecifyJdk: Boolean = false,
        skipDefaultLibraryModels: Boolean = false,
        skipCuratedModels: Boolean = false,
        logPrefix: String = "xlint library-models",
    ) {
        output.parentFile?.mkdirs()
        val args = mutableListOf(output.absolutePath)
        jspecifyJdkAstubx?.let { args += listOf("--jspecify-jdk-astubx", it.absolutePath) }
        val lookupFiles = lookupClasspath.filter { it.isFile }.sortedBy { it.absolutePath }
        if (lookupFiles.isNotEmpty()) {
            args += "--lookup-classpath"
            args += lookupFiles.joinToString(File.pathSeparator) { it.absolutePath }
        }
        if (skipJSpecifyJdk) args += "--skip-jspecify-jdk"
        if (skipDefaultLibraryModels) args += "--skip-default-library-models"
        if (skipCuratedModels) args += "--skip-curated-models"
        val command = runner.buildToolCommand(CONVERTER_MAIN_CLASS, args)
        log.info("Generating NullAway library models stub: ${output.absolutePath}")
        runner.execute(command, workDir, log, logPrefix)
        if (!output.isFile) {
            throw MojoFailureException(
                "XLint NullAway library-models converter did not produce ${output.absolutePath}"
            )
        }
    }
}
