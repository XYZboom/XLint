package io.github.xyzboom.xlint.analysis

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NullabilityFactMergerTest {
    private val method = Subject.JavaMethod(
        owner = "com/example/Foo",
        name = "bar",
        descriptor = "()Ljava/lang/String;",
    )

    private fun model(value: JavaNullability): JavaNullabilityModel {
        return JavaNullabilityModel.fromSnapshot(
            NullabilitySnapshot(
                facts = listOf(NullabilityFact(method, Element.Return, value = value))
            )
        )
    }

    @Test
    fun `higher priority overrides lower priority and unknown never erases precise facts`() {
        val merged = NullabilityFactMerger.merge(
            listOf(
                300 to listOf(NullabilityFact(method, Element.Return, value = JavaNullability.NULLABLE)),
                400 to listOf(NullabilityFact(method, Element.Return, value = JavaNullability.NONNULL)),
                500 to listOf(NullabilityFact(method, Element.Return, value = JavaNullability.UNKNOWN)),
            )
        )
        assertEquals(JavaNullability.NONNULL, merged.lookup(method, Element.Return))
    }

    @Test
    fun `merge models ignores unknown from later models`() {
        val merged = NullabilityFactMerger.mergeModels(
            listOf(model(JavaNullability.NONNULL), model(JavaNullability.UNKNOWN))
        )
        assertEquals(JavaNullability.NONNULL, merged.lookup(method, Element.Return))
    }

    @Test
    fun `all unknown produces empty model`() {
        val merged = NullabilityFactMerger.mergeModels(listOf(model(JavaNullability.UNKNOWN)))
        assertTrue(merged.isEmpty())
    }
}
