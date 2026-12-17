package io.github.xyzboom.xlint

import com.github.tnoalex.specs.AnalyzerSpec
import io.github.xyzboom.xlint.analysis.DefaultNullabilityQueryService
import io.github.xyzboom.xlint.analysis.NullabilityBackend
import io.github.xyzboom.xlint.analysis.NullabilityQueryClient
import io.github.xyzboom.xlint.compiler.ICompilerEnvContext
import io.github.xyzboom.xlint.config.loadConfig
import io.github.xyzboom.xlint.processor.IJavaProcessor
import io.github.xyzboom.xlint.processor.IKotlinProcessor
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
        compilerEnvContext.runAnalyze {
            val context = XLintContext(this, analyzerSpec.confidenceLevel, nullabilityBackend)
            val providers = ServiceLoader.load(IProcessorProvider::class.java)
            val processors = if (analyzerSpec.debugSpec.disableAnyElse.isNotEmpty()) {
                providers.flatMap { it.getProcessorFromNames(analyzerSpec.debugSpec.disableAnyElse) }
            } else {
                providers.flatMap { it.getAllProcessors() }
            }

            // Load config once and inject into each processor
            val config = loadConfig(analyzerSpec.extendRulePath)
            for (processor in processors) {
                processor.configure(config)
            }

            val includedFilePaths = resolveIncludedFilePaths(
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
            result = context
        }
        return result!!
    }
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