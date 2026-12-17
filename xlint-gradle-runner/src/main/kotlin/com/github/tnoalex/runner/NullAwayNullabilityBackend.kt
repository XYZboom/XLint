package com.github.tnoalex.runner

import io.github.xyzboom.xlint.analysis.CompositeNullabilityBackend
import io.github.xyzboom.xlint.analysis.JarInferNullabilityBackend
import io.github.xyzboom.xlint.analysis.NullabilityBackend
import io.github.xyzboom.xlint.analysis.NullabilityBackendProvider
import io.github.xyzboom.xlint.analysis.NullabilityFact
import io.github.xyzboom.xlint.analysis.NullabilityFactSource
import io.github.xyzboom.xlint.analysis.SnapshotFileAdapter
import io.github.xyzboom.xlint.analysis.SnapshotFileFactSource
import io.github.xyzboom.xlint.compiler.ICompilerEnvContext
import java.io.File

/**
 * Nullability backend for NullAway whole-program results.
 *
 * In Gradle runs it composes project source facts, optional library snapshot
 * files (JDK/external annotations/library models), and classpath JAR/AAR facts
 * from JarInfer into one deterministic model.
 */
object NullAwayNullabilityBackendProvider : NullabilityBackendProvider {
    const val PRIORITY_SOURCE = 400
    const val PRIORITY_LIBRARY = 300
    const val PRIORITY_DEPENDENCY_SOURCE = 280
    const val PRIORITY_LIBRARY_MODELS = 250
    const val PRIORITY_JAR_INFER = 200
    const val OPTION_FILE = "file"
    const val OPTION_LIBRARY_FILES = "libraryFiles"
    const val OPTION_DEPENDENCY_SOURCE_FILES = "dependencySourceFiles"
    const val OPTION_LIBRARY_MODEL_FILES = "libraryModelFiles"
    const val OPTION_JAR_INFER = "jarInfer"
    const val OPTION_JAR_INFER_CACHE = "jarInferCache"
    const val OPTION_JAR_INFER_PACKAGE = "jarInferPackage"

    override val id: String = "nullaway"

    override fun create(options: Map<String, String>): NullabilityBackend {
        return create(options, null)
    }

    override fun create(
        options: Map<String, String>,
        environment: ICompilerEnvContext?,
    ): NullabilityBackend {
        val sources = ArrayList<NullabilityFactSource>()

        val sourceFile = options[OPTION_FILE]?.trim().orEmpty()
        if (sourceFile.isNotEmpty()) {
            sources += SnapshotFileFactSource(
                adapter = SnapshotFileAdapter(mapOf(OPTION_FILE to sourceFile)),
                priority = PRIORITY_SOURCE,
            )
        }

        val libraryFiles = options[OPTION_LIBRARY_FILES]?.trim().orEmpty()
        if (libraryFiles.isNotEmpty()) {
            libraryFiles
                .split(File.pathSeparatorChar)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sorted()
                .forEach { path ->
                    sources += SnapshotFileFactSource(
                        adapter = SnapshotFileAdapter(mapOf(OPTION_FILE to path)),
                        priority = PRIORITY_LIBRARY,
                    )
                }
        }

        val dependencySourceFiles = options[OPTION_DEPENDENCY_SOURCE_FILES]?.trim().orEmpty()
        if (dependencySourceFiles.isNotEmpty()) {
            dependencySourceFiles
                .split(File.pathSeparatorChar)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sorted()
                .forEach { path ->
                    sources += SnapshotFileFactSource(
                        adapter = SnapshotFileAdapter(mapOf(OPTION_FILE to path)),
                        priority = PRIORITY_DEPENDENCY_SOURCE,
                    )
                }
        }

        val libraryModelFiles = options[OPTION_LIBRARY_MODEL_FILES]?.trim().orEmpty()
        if (libraryModelFiles.isNotEmpty()) {
            libraryModelFiles
                .split(File.pathSeparatorChar)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sorted()
                .forEach { path ->
                    sources += SnapshotFileFactSource(
                        adapter = SnapshotFileAdapter(mapOf(OPTION_FILE to path)),
                        priority = PRIORITY_LIBRARY_MODELS,
                    )
                }
        }

        val jarInferEnabled = options[OPTION_JAR_INFER]?.trim()?.lowercase() != "false"
        val classpath = environment?.classpath.orEmpty()
        if (jarInferEnabled && classpath.isNotEmpty()) {
            val jarOptions = LinkedHashMap<String, String>()
            options[OPTION_JAR_INFER_CACHE]?.trim()?.takeIf { it.isNotEmpty() }?.let {
                jarOptions["cacheDir"] = it
            }
            options[OPTION_JAR_INFER_PACKAGE]?.trim()?.takeIf { it.isNotEmpty() }?.let {
                jarOptions["package"] = it
            }
            val jarBackend = JarInferNullabilityBackend(jarOptions, classpath)
            sources += object : NullabilityFactSource {
                override val priority: Int = PRIORITY_JAR_INFER
                override fun facts(): List<NullabilityFact> = jarBackend.snapshot().facts()
            }
        }

        return CompositeNullabilityBackend(sources)
    }
}
