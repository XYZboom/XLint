package com.github.tnoalex

import com.github.tnoalex.foundation.LaunchEnvironment
import com.github.tnoalex.specs.*

fun buildSpec(args: HashMap<String, Any?>): AnalyzerSpec {
    val analyzerSpec: AnalyzerSpec = SpecificationBuilder(args).next(KotlinCompilerSpec::class)
        .withCurrentArtifact("kotlinCompilerSpec")
        .withPartOfCurrentArtifact("srcPathPrefix") { (it as KotlinCompilerSpec).srcPath.toFile().canonicalPath }
        .next(FormatterSpec::class)
        .withCurrentArtifact("formatterSpec")
        .next(DebugSpec::class)
        .withCurrentArtifact("debugSpec")
        .setProperty("launchEnvironment", LaunchEnvironment.CLI)
        .next(AnalyzerSpec::class)
        .build() ?: throw IllegalStateException("Arguments parser error")
    return analyzerSpec
}