package io.github.xyzboom.xlint.gradle

/**
 * JSON shape understood by `com.github.tnoalex.runner.XLintRunner` in
 * `xlint-cli`. Keep field names in sync with `XLintRunConfig`.
 */
data class XLintGradleRunConfig(
    val sourcePaths: List<String> = emptyList(),
    val sourcePathPrefix: String? = null,
    val majorLang: String = "kotlin",
    val withLang: String? = null,
    val sourcePath: String = "",
    val includeFiles: List<String> = emptyList(),
    val classpath: List<String> = emptyList(),
    val jdkHome: String? = null,
    val languageVersion: String = "2.3",
    val apiVersion: String = "2.3",
    val jvmTarget: String = "1.8",
    val kotlinStdLibPath: String? = null,
    val resultOutPath: String = "",
    val resultOutPrefix: String = "",
    val resultFormats: List<String> = emptyList(),
    val consoleReport: Boolean = true,
    val severityLevel: String = "SUGGESTION",
    val confidenceLevel: String = "LOW",
    val enabledProcessors: List<String> = emptyList(),
    val disabledProcessors: List<String> = emptyList(),
    val overlayCacheDir: String? = null,
    val extendRulePath: String? = null,
    val nullability: XLintGradleNullabilityConfig = XLintGradleNullabilityConfig(),
    val useNullabilityQuery: Boolean = false,
)

data class XLintGradleNullabilityConfig(
    val defaultBackend: XLintGradleBackendSpec = XLintGradleBackendSpec(),
    val scopedBackends: Map<String, XLintGradleBackendSpec> = emptyMap(),
)

data class XLintGradleBackendSpec(
    val id: String = "default",
    val options: Map<String, String> = emptyMap(),
)
