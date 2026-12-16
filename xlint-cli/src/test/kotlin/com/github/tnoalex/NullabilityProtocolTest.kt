package com.github.tnoalex

import io.github.xyzboom.xlint.analysis.DefaultNullabilityQueryService
import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.JavaNullabilityModel
import io.github.xyzboom.xlint.analysis.NullabilityBackendRegistry
import io.github.xyzboom.xlint.analysis.NullabilityFact
import io.github.xyzboom.xlint.analysis.NullabilityQueryClient
import io.github.xyzboom.xlint.analysis.NullabilitySnapshot
import io.github.xyzboom.xlint.analysis.Subject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NullabilityProtocolTest {
    private val method = Subject.JavaMethod(
        owner = "com/example/Foo",
        name = "bar",
        descriptor = "(Ljava/lang/String;)Ljava/lang/String;",
    )

    @Test
    fun defaultServiceReturnsUnknownForEveryQuery() {
        val service = DefaultNullabilityQueryService()

        assertEquals(JavaNullability.UNKNOWN, service.query(method, Element.Return))
        assertEquals(JavaNullability.UNKNOWN, service.query(method, Element.Parameter(0)))
        assertTrue(service.snapshot().facts.isEmpty())
    }

    @Test
    fun defaultClientFallsBackToUnknown() {
        val client = NullabilityQueryClient(DefaultNullabilityQueryService())

        assertTrue(client.snapshot().isEmpty())
        assertEquals(JavaNullability.UNKNOWN, client.query(method, Element.Return))
    }

    @Test
    fun modelUsesSnapshotFactsAndFallsBackForMissingEntries() {
        val model = JavaNullabilityModel.fromSnapshot(
            NullabilitySnapshot(
                facts = listOf(
                    NullabilityFact(method, Element.Return, value = JavaNullability.NULLABLE),
                    NullabilityFact(method, Element.Parameter(0), value = JavaNullability.NONNULL),
                )
            )
        )

        assertEquals(JavaNullability.NULLABLE, model.lookup(method, Element.Return))
        assertEquals(JavaNullability.NONNULL, model.lookup(method, Element.Parameter(0)))
        assertEquals(JavaNullability.UNKNOWN, model.lookup(method, Element.Parameter(1)))
    }

    @Test
    fun clientCachesSnapshotFromService() {
        val service = object : io.github.xyzboom.xlint.analysis.NullabilityQueryService {
            override fun query(subject: Subject, element: Element, property: String): JavaNullability {
                return JavaNullability.NONNULL
            }

            override fun snapshot(properties: List<String>): NullabilitySnapshot {
                return NullabilitySnapshot()
            }
        }
        val client = NullabilityQueryClient(service)

        assertTrue(client.snapshot().isEmpty())
        assertEquals(JavaNullability.UNKNOWN, client.snapshot().lookup(method, Element.Return))
    }

    @Test
    fun registryResolvesDefaultBackendAndRejectsUnknownId() {
        val registry = NullabilityBackendRegistry.default()

        assertTrue("default" in registry.availableIds())
        val backend = registry.create("default")
        assertEquals(JavaNullability.UNKNOWN, backend.query(method, Element.Return))

        val error = runCatching { registry.create("missing") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error!!.message!!.contains("Available: default"))
    }
}
