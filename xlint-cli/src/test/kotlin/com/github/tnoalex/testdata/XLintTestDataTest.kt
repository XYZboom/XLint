package com.github.tnoalex.testdata

import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * Base class for generated testData tests.
 *
 * Each test data file gets its own generated `@Test` method (see the `generateTestDataTests`
 * Gradle task), so tests can be discovered, traced via `@TestMetadata`, and run individually
 * from Gradle or the IDE.
 */
@Execution(ExecutionMode.SAME_THREAD)
abstract class XLintTestDataTest {
    protected fun runTestDataFile(relativePath: String) {
        TestDataRunner.runTestDataFile(TestDataPaths.resolve(relativePath))
    }
}
