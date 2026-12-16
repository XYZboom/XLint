package com.github.tnoalex.testdata

import java.nio.file.Path

/**
 * Identifies the test data source handled by a generated test method or class.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class TestMetadata(val value: String)

/**
 * Marks the root directory against which generated test paths are resolved.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class TestDataPath(val value: String)

object TestDataPaths {
    const val ROOT_PROPERTY = "xlint.testData.root"
    const val PROJECT_ROOT = "\$PROJECT_ROOT"

    fun testDataRoot(): Path =
        Path.of(System.getProperty(ROOT_PROPERTY) ?: "src/test/testData").toAbsolutePath().normalize()

    fun resolve(relativePath: String): Path = testDataRoot().resolve(relativePath)
}
