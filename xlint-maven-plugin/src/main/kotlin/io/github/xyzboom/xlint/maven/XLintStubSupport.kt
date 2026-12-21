package io.github.xyzboom.xlint.maven

import org.apache.maven.plugin.MojoFailureException
import org.apache.maven.plugin.logging.Log
import java.io.File

/** Shared entry point for converting annotated class directories to a stub JAR. */
internal object XLintStubSupport {
    private const val CONVERTER_MAIN_CLASS =
        "com.github.tnoalex.runner.NullAwayAnnotatorStubConverter"

    fun generate(
        runner: XLintMavenRunner,
        output: File,
        classDirs: List<File>,
        workDir: File,
        log: Log,
        logPrefix: String = "xlint stub",
    ) {
        if (classDirs.isEmpty()) {
            throw MojoFailureException("XLint stub conversion requires at least one classes directory")
        }
        output.parentFile?.mkdirs()
        val command = runner.buildToolCommand(
            CONVERTER_MAIN_CLASS,
            listOf(output.absolutePath) + classDirs.map { it.absolutePath },
        )
        log.info("Building annotated stub JAR: ${output.absolutePath}")
        runner.execute(command, workDir, log, logPrefix)
        if (!output.isFile) {
            throw MojoFailureException("XLint stub converter did not produce ${output.absolutePath}")
        }
    }
}
