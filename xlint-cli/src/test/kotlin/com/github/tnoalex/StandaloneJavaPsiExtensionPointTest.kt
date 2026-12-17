package com.github.tnoalex

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StandaloneJavaPsiExtensionPointTest {
    @Test
    fun customExceptionHandlerExtensionPointIsRegistered() {
        createCompilerContext("resources@initializerNullability").use {
            val key = Class.forName("com.intellij.codeInsight.CustomExceptionHandler")
                .getField("KEY")
                .get(null)
            val point = key.javaClass.getMethod("getPoint").invoke(key)
            val size = point.javaClass.getMethod("size").invoke(point) as Int
            assertTrue(size >= 0)
        }
    }
}
