package com.github.tnoalex

import com.github.tnoalex.formatter.FormatterTypeEnum
import com.github.tnoalex.foundation.LaunchEnvironment
import com.github.tnoalex.issues.ConfidenceLevel
import com.github.tnoalex.issues.Severity
import com.github.tnoalex.parser.CliCompilerEnvironmentContext
import com.github.tnoalex.specs.AnalyzerSpec
import com.github.tnoalex.specs.DebugSpec
import com.github.tnoalex.specs.FormatterSpec
import com.github.tnoalex.specs.KotlinCompilerSpec
import io.github.xyzboom.xlint.XLintApplication
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import java.io.File
import java.nio.file.Paths

@Execution(ExecutionMode.SAME_THREAD)
class IncludeFilesFilterTest {
    private fun analyzerSpecFor(sourceRoot: String, includeFiles: List<String>): Pair<AnalyzerSpec, KotlinCompilerSpec> {
        val root = Paths.get(sourceRoot)
        val compilerSpec = KotlinCompilerSpec(
            srcPath = root,
            classpath = listOf(root),
            jdkHome = Paths.get(System.getProperty("java.home")),
            kotlinStdLibPath = File(CharRange::class.java.protectionDomain.codeSource.location.toURI()).toPath(),
            disableCompilerLog = true,
        )
        val analyzerSpec = AnalyzerSpec(
            majorLang = "kotlin",
            withLang = "java",
            severityLevel = Severity.SUGGESTION,
            confidenceLevel = ConfidenceLevel.EXTREMELY_LOW,
            kotlinCompilerSpec = compilerSpec,
            formatterSpec = FormatterSpec(
                srcPathPrefix = root.toFile().canonicalPath,
                resultOutPath = root,
                resultOutPrefix = "",
                resultFormat = FormatterTypeEnum.JSON,
            ),
            launchEnvironment = LaunchEnvironment.CLI,
            debugSpec = DebugSpec(),
            includeFiles = includeFiles,
        )
        return analyzerSpec to compilerSpec
    }

    @Test
    fun includeFileRestrictsProcessorTraversalButKeepsProjectSources() {
        val root = resolveTestResources("resources@unusedImport")
        val included = "pkg0/UnusedImport0.kt"
        val (spec, compilerSpec) = analyzerSpecFor(root, listOf(included))

        CliCompilerEnvironmentContext(compilerSpec).use { env ->
            assertTrue(env.ktSourceFiles.size > 1, "The test project must contain multiple Kotlin files")
            val context = XLintApplication(spec, env).run()
            assertTrue(context.issues.isNotEmpty())
            assertTrue(
                context.issues.all { issue ->
                    issue.affectedFiles.isNotEmpty() &&
                        issue.affectedFiles.all { it.endsWith("UnusedImport0.kt") }
                },
                "Only issues from $included should be reported",
            )
        }
    }

    @Test
    fun excludingFilesKeepsOtherFilesAvailableForResolution() {
        val root = resolveTestResources("resources@unusedImport")
        val (spec, compilerSpec) = analyzerSpecFor(root, listOf("pkg1/UnUsedImportJava.java"))

        CliCompilerEnvironmentContext(compilerSpec).use { env ->
            val context = XLintApplication(spec, env).run()
            assertFalse(
                context.issues.any { issue -> issue.affectedFiles.any { it.endsWith("UnusedImport0.kt") } },
                "Issues from non-included files must not be reported",
            )
        }
    }
}
