package com.github.tnoalex.runner

/**
 * Structured, CLI-independent input for running XLint core directly.
 *
 * Build tools (for example the Gradle plugin) serialize this shape to JSON and
 * launch [XLintRunner] in a separate JVM. No XLint CLI argument parsing is
 * involved.
 */
data class XLintRunConfig(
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
    val nullability: XLintNullabilityConfig = XLintNullabilityConfig(),
    /** Query the configured snapshots again in processors; stubs alone are authoritative by default. */
    val useNullabilityQuery: Boolean = false,
)

data class XLintNullabilityConfig(
    val defaultBackend: XLintBackendSpecConfig = XLintBackendSpecConfig(),
    val scopedBackends: Map<String, XLintBackendSpecConfig> = emptyMap(),
)

data class XLintBackendSpecConfig(
    val id: String = "default",
    val options: Map<String, String> = emptyMap(),
)
