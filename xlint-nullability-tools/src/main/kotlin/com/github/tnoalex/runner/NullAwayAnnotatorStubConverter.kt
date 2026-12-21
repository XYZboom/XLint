package com.github.tnoalex.runner

import java.io.File

/**
 * Packages compiled class directories produced by NullAwayAnnotator into an
 * annotated stub JAR. The classfiles already carry the annotations injected by
 * the annotator, so no intermediate fact protocol is needed.
 */
object NullAwayAnnotatorStubConverter {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty()) {
            System.err.println(
                "usage: NullAwayAnnotatorStubConverter <output-stub.jar> " +
                    "[--analyzed-classes <class_records.tsv>]... <classesDir>..."
            )
            kotlin.system.exitProcess(2)
        }
        val output = File(args[0])
        val classDirs = ArrayList<File>()
        var index = 1
        while (index < args.size) {
            when (args[index]) {
                "--analyzed-classes" -> {
                    index++
                    if (index >= args.size) {
                        System.err.println("--analyzed-classes requires a file path")
                        kotlin.system.exitProcess(2)
                    }
                }
                else -> classDirs.add(File(args[index]))
            }
            index++
        }
        val existingDirs = classDirs.filter { it.isDirectory }
        if (existingDirs.isEmpty()) {
            System.err.println(
                "XLint NullAwayAnnotator stub: no compiled classes directories found; " +
                    "check the target build command and annotated classes directories"
            )
            kotlin.system.exitProcess(1)
        }
        output.parentFile?.mkdirs()
        val result = NullabilityOverlayBuilder.packAnnotatedClasses(
            existingDirs.map { it.toPath() },
            output.toPath(),
            StubOrigin.ANALYSIS,
        )
        if (result.classCount == 0) {
            System.err.println(
                "XLint NullAwayAnnotator stub: no compiled Java classes found in " +
                    existingDirs.joinToString()
            )
            kotlin.system.exitProcess(1)
        }
        println(
            "XLint NullAwayAnnotator stub: ${result.classCount} classes -> ${output.absolutePath}"
        )
    }

    fun pack(classDirs: List<File>, output: File): NullabilityOverlayBuilder.OverlayResult {
        output.parentFile?.mkdirs()
        return NullabilityOverlayBuilder.packAnnotatedClasses(
            classDirs.map { it.toPath() },
            output.toPath(),
            StubOrigin.ANALYSIS,
        )
    }
}
