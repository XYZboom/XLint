package io.github.xyzboom.xlint

import com.github.tnoalex.specs.AnalyzerSpec
import com.github.tnoalex.specs.DebugSpec
import io.github.xyzboom.xlint.analysis.DefaultNullabilityQueryService
import io.github.xyzboom.xlint.analysis.NullabilityBackend
import io.github.xyzboom.xlint.analysis.NullabilityQueryClient
import io.github.xyzboom.xlint.compiler.ICompilerEnvContext
import io.github.xyzboom.xlint.config.loadConfig
import io.github.xyzboom.xlint.processor.IJavaProcessor
import io.github.xyzboom.xlint.processor.IKotlinProcessor
import io.github.xyzboom.xlint.processor.IProcessor
import io.github.xyzboom.xlint.processor.IProcessorProvider
import com.intellij.psi.PsiFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader

class XLintApplication private constructor(
    private val analyzerSpec: AnalyzerSpec,
    private val compilerEnvContext: ICompilerEnvContext,
    private val nullabilityBackend: NullabilityBackend,
) {
    companion object {
        @JvmStatic
        operator fun invoke(
            analyzerSpec: AnalyzerSpec,
            compiler: ICompilerEnvContext,
            nullabilityBackend: NullabilityBackend =
                NullabilityQueryClient(DefaultNullabilityQueryService()),
        ): XLintApplication {
            return XLintApplication(analyzerSpec, compiler, nullabilityBackend)
        }
    }

    fun run(): XLintContext {
        var result: XLintContext? = null
        var processors: List<IProcessor> = emptyList()
        var includedFilePaths: Set<Path> = emptySet()
        var hooksFinished = false

        compilerEnvContext.runKotlinAnalyze {
            val context = XLintContext(this, analyzerSpec.confidenceLevel, nullabilityBackend)
            result = context
            processors = loadProcessors()
            configureProcessors(processors)

            includedFilePaths = resolveIncludedFilePaths(
                analyzerSpec.includeFiles,
                analyzerSpec.kotlinCompilerSpec?.srcPath,
            )
            with(context) {
                for (processor in processors) {
                    processor.onBeforeProcess()
                }
                for (ktSource in compilerEnvContext.ktSourceFiles) {
                    if (!ktSource.isIncludedInAnalysis(includedFilePaths)) continue
                    for (processor in processors.asSequence().filterIsInstance<IKotlinProcessor>()) {
                        processor.process(ktSource)
                    }
                }
                if (compilerEnvContext.javaSourceFiles.isEmpty()) {
                    for (processor in processors) {
                        processor.onAfterProcess()
                    }
                    hooksFinished = true
                }
            }
        }

        if (!hooksFinished && compilerEnvContext.javaSourceFiles.isNotEmpty()) {
            compilerEnvContext.runJavaAnalyze {
                val context = result ?: error("XLintContext was not created")
                context.session = this
                with(context) {
                    for (javaSource in compilerEnvContext.javaSourceFiles) {
                        if (!javaSource.isIncludedInAnalysis(includedFilePaths)) continue
                        for (processor in processors.asSequence().filterIsInstance<IJavaProcessor>()) {
                            processor.process(javaSource)
                        }
                    }
                    for (processor in processors) {
                        processor.onAfterProcess()
                    }
                }
                hooksFinished = true
            }
        }
        return result!!
    }

    private fun loadProcessors(): List<IProcessor> {
        val providers = ServiceLoader.load(IProcessorProvider::class.java)
        return selectProcessors(providers, analyzerSpec.debugSpec)
    }

    private fun configureProcessors(processors: List<IProcessor>) {
        val config = loadConfig(analyzerSpec.extendRulePath)
        for (processor in processors) {
            processor.configure(config)
        }
    }
}

internal fun selectProcessors(
    providers: Iterable<IProcessorProvider>,
    debugSpec: DebugSpec,
): List<IProcessor> {
    val providerList = providers.toList()
    val allProcessors = providerList.flatMap { it.getAllProcessors() }
    val byName = allProcessors.associateBy { it::class.java.simpleName }
    val requested = debugSpec.disableAnyElse + debugSpec.enableAnyElse
    val unknown = requested.filterNot { it in byName }.distinct()
    require(unknown.isEmpty()) {
        "Unknown processor(s): ${unknown.joinToString(", ")}. " +
            "Available: ${byName.keys.sorted().joinToString(", ")}"
    }
    val allowList = debugSpec.disableAnyElse
    if (allowList.isNotEmpty()) {
        val allowed = allowList.toSet()
        return allProcessors.filter { it::class.java.simpleName in allowed }
    }
    val denyList = debugSpec.enableAnyElse.toSet()
    if (denyList.isEmpty()) return allProcessors
    return allProcessors.filterNot { it::class.java.simpleName in denyList }
}

internal fun resolveIncludedFilePaths(includeFiles: List<String>, sourceRoot: Path?): Set<Path> {
    if (includeFiles.isEmpty()) return emptySet()
    return includeFiles.map { raw ->
        val path = Path.of(raw)
        val resolved = if (path.isAbsolute) path else (sourceRoot ?: Path.of("")).resolve(path)
        val normalized = resolved.toAbsolutePath().normalize()
        if (!Files.isRegularFile(normalized)) {
            throw IllegalArgumentException(
                "Included file does not exist or is not a regular file: $raw (resolved to $normalized)"
            )
        }
        normalized
    }.toSet()
}

internal fun PsiFile.isIncludedInAnalysis(includedPaths: Set<Path>): Boolean {
    if (includedPaths.isEmpty()) return true
    val filePath = virtualFile?.path ?: return false
    return Path.of(filePath).toAbsolutePath().normalize() in includedPaths
}