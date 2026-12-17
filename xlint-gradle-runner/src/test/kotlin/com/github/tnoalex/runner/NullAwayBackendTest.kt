package com.github.tnoalex.runner

import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.JavaNullabilityScope
import io.github.xyzboom.xlint.analysis.NullabilityBackendConfig
import io.github.xyzboom.xlint.analysis.NullabilityBackendRegistry
import io.github.xyzboom.xlint.analysis.NullabilityBackendSpec
import io.github.xyzboom.xlint.analysis.Subject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class NullAwayBackendTest {
    @TempDir
    lateinit var tempDir: Path

    private val method = Subject.JavaMethod(
        owner = "com/example/Foo",
        name = "bar",
        descriptor = "(Ljava/lang/String;)Ljava/lang/String;",
    )
    private val field = Subject.JavaField(
        owner = "com/example/Foo",
        name = "value",
        descriptor = "Ljava/lang/String;",
    )

    @Test
    fun readsMethodParameterReturnAndFieldFacts() {
        val snapshot = writeSnapshot(
            "valid.json",
            """
            {
              "protocolVersion": "0.1",
              "facts": [
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "com/example/Foo",
                    "name": "bar",
                    "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
                  },
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "nullable"
                },
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "com/example/Foo",
                    "name": "bar",
                    "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
                  },
                  "element": {"kind": "parameter", "index": 0},
                  "property": "nullability",
                  "value": "nonNull"
                },
                {
                  "subject": {
                    "language": "java",
                    "kind": "field",
                    "owner": "com/example/Foo",
                    "name": "value",
                    "descriptor": "Ljava/lang/String;"
                  },
                  "element": {"kind": "field"},
                  "property": "nullability",
                  "value": "nullable"
                }
              ]
            }
            """.trimIndent(),
        )

        val backend = gradleRunnerRegistry()
            .create("nullaway", mapOf("file" to snapshot.toString()))

        assertEquals(JavaNullability.NULLABLE, backend.query(method, Element.Return))
        assertEquals(JavaNullability.NONNULL, backend.query(method, Element.Parameter(0)))
        assertEquals(JavaNullability.UNKNOWN, backend.query(method, Element.Parameter(1)))
        assertEquals(JavaNullability.NULLABLE, backend.query(field, Element.Field))
    }

    @Test
    fun skipsUnknownAndInvalidFacts() {
        val snapshot = writeSnapshot(
            "partial.json",
            """
            {
              "protocolVersion": "0.1",
              "facts": [
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "com/example/Foo",
                    "name": "bar",
                    "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
                  },
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "unknown"
                },
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "com/example/Foo",
                    "name": "bar",
                    "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
                  },
                  "element": {"kind": "parameter", "index": 0},
                  "property": "unsupported",
                  "value": "nullable"
                },
                {
                  "subject": {"language": "java", "kind": "method"},
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "nullable"
                },
                {
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "nullable"
                },
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "com/example/Foo",
                    "name": "bar",
                    "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
                  },
                  "property": "nullability",
                  "value": "nullable"
                }
              ]
            }
            """.trimIndent(),
        )

        val backend = gradleRunnerRegistry()
            .create("nullaway", mapOf("file" to snapshot.toString()))

        assertEquals(JavaNullability.UNKNOWN, backend.query(method, Element.Return))
        assertEquals(JavaNullability.UNKNOWN, backend.query(method, Element.Parameter(0)))
        assertTrue(backend.snapshot().isEmpty())
    }

    @Test
    fun invalidOrMissingSnapshotFallsBackToUnknown() {
        val malformed = writeSnapshot("malformed.json", "{not-json")
        val wrongVersion = writeSnapshot(
            "wrong-version.json",
            """{"protocolVersion":"9.9","facts":[]}""",
        )

        val missingBackend = gradleRunnerRegistry().create(
            "nullaway",
            mapOf("file" to tempDir.resolve("missing.json").toString()),
        )
        val missing = runCatching { missingBackend.snapshot() }.exceptionOrNull()
        assertTrue(missing is IllegalArgumentException)

        val backends = listOf(
            gradleRunnerRegistry().create("nullaway", emptyMap()),
            gradleRunnerRegistry().create(
                "nullaway",
                mapOf("file" to malformed.toString()),
            ),
            gradleRunnerRegistry().create(
                "nullaway",
                mapOf("file" to wrongVersion.toString()),
            ),
        )

        for (backend in backends) {
            assertTrue(backend.snapshot().isEmpty())
            assertEquals(JavaNullability.UNKNOWN, backend.query(method, Element.Return))
            assertEquals(JavaNullability.UNKNOWN, backend.query(method, Element.Parameter(0)))
        }
    }

    @Test
    fun routesNullAwayBackendByScope() {
        val snapshot = writeSnapshot(
            "scoped.json",
            """
            {
              "protocolVersion": "0.1",
              "facts": [
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "com/example/Foo",
                    "name": "bar",
                    "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
                  },
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "nullable"
                }
              ]
            }
            """.trimIndent(),
        )
        val backend = gradleRunnerRegistry().create(
            NullabilityBackendConfig(
                defaultBackend = NullabilityBackendSpec("default"),
                scopedBackends = mapOf(
                    JavaNullabilityScope.SOURCE to NullabilityBackendSpec(
                        "nullaway",
                        mapOf("file" to snapshot.toString()),
                    )
                ),
            )
        )

        assertEquals(
            JavaNullability.NULLABLE,
            backend.query(method, Element.Return, JavaNullabilityScope.SOURCE),
        )
        assertEquals(
            JavaNullability.UNKNOWN,
            backend.query(method, Element.Return, JavaNullabilityScope.JAR),
        )
    }

    @Test
    fun defaultRegistryDoesNotExposeNullAwayBackendToCli() {
        val registry = NullabilityBackendRegistry.default()

        assertFalse("nullaway" in registry.availableIds())
        val error = runCatching { registry.create("nullaway") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun composesSourceAndLibrarySnapshotsWithPriority() {
        val libraryMethod = Subject.JavaMethod(
            owner = "java/lang/String",
            name = "valueOf",
            descriptor = "(Ljava/lang/Object;)Ljava/lang/String;",
        )
        val source = writeSnapshot(
            "source.json",
            """
            {
              "protocolVersion": "0.1",
              "facts": [
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "com/example/Foo",
                    "name": "bar",
                    "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
                  },
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "nullable"
                }
              ]
            }
            """.trimIndent(),
        )
        val library = writeSnapshot(
            "library.json",
            """
            {
              "protocolVersion": "0.1",
              "facts": [
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "com/example/Foo",
                    "name": "bar",
                    "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
                  },
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "nonNull"
                },
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "java/lang/String",
                    "name": "valueOf",
                    "descriptor": "(Ljava/lang/Object;)Ljava/lang/String;"
                  },
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "nonNull"
                }
              ]
            }
            """.trimIndent(),
        )

        val backend = gradleRunnerRegistry().create(
            "nullaway",
            mapOf(
                "file" to source.toString(),
                "libraryFiles" to library.toString(),
            ),
        )

        assertEquals(JavaNullability.NULLABLE, backend.query(method, Element.Return))
        assertEquals(JavaNullability.NONNULL, backend.query(libraryMethod, Element.Return))
    }

    @Test
    fun userLibrarySnapshotsOverrideLibraryModelsAndModelsAreQueryable() {
        fun snapshot(name: String, value: String): Path = writeSnapshot(
            name,
            """
            {
              "protocolVersion": "0.1",
              "facts": [
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "com/example/Foo",
                    "name": "bar",
                    "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
                  },
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "$value"
                }
              ]
            }
            """.trimIndent(),
        )
        val model = snapshot("model.json", "nonNull")
        val user = snapshot("user.json", "nullable")
        val registry = gradleRunnerRegistry()

        val modelOnly = registry.create(
            "nullaway",
            mapOf("libraryModelFiles" to model.toString(), "jarInfer" to "false"),
        )
        assertEquals(JavaNullability.NONNULL, modelOnly.query(method, Element.Return))

        val withUser = registry.create(
            "nullaway",
            mapOf(
                "libraryModelFiles" to model.toString(),
                "libraryFiles" to user.toString(),
                "jarInfer" to "false",
            ),
        )
        assertEquals(JavaNullability.NULLABLE, withUser.query(method, Element.Return))
    }

    @Test
    fun dependencySourceSnapshotsSitBetweenCuratedLibrariesAndLibraryModels() {
        val noArgMethod = Subject.JavaMethod(
            owner = "com/example/Foo",
            name = "bar",
            descriptor = "()Ljava/lang/String;",
        )
        fun snapshot(name: String, value: String, owner: String, methodName: String): Path = writeSnapshot(
            name,
            """
            {
              "protocolVersion": "0.1",
              "facts": [
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "$owner",
                    "name": "$methodName",
                    "descriptor": "()Ljava/lang/String;"
                  },
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "$value"
                }
              ]
            }
            """.trimIndent(),
        )
        val source = snapshot("project-source.json", "nullable", "com/example/Foo", "bar")
        val dependency = snapshot("dependency-source.json", "nonNull", "com/example/Foo", "bar")
        val dependencyOnly = snapshot("dependency-only.json", "nonNull", "org/example/Lib", "value")
        val curated = snapshot("curated-library.json", "nullable", "com/example/Foo", "bar")

        // dependencySourceFiles is analyzable on its own.
        val dependencyBackend = gradleRunnerRegistry().create(
            "nullaway",
            mapOf("dependencySourceFiles" to dependencyOnly.toString(), "jarInfer" to "false"),
        )
        assertEquals(
            JavaNullability.NONNULL,
            dependencyBackend.query(
                Subject.JavaMethod("org/example/Lib", "value", "()Ljava/lang/String;"),
                Element.Return,
            ),
        )

        // Project source overrides dependency source; curated librarySnapshots
        // override dependency source as well.
        val composed = gradleRunnerRegistry().create(
            "nullaway",
            mapOf(
                "file" to source.toString(),
                "dependencySourceFiles" to dependency.toString(),
                "libraryFiles" to curated.toString(),
                "jarInfer" to "false",
            ),
        )
        assertEquals(JavaNullability.NULLABLE, composed.query(noArgMethod, Element.Return))

        val dependencyVersusCurated = gradleRunnerRegistry().create(
            "nullaway",
            mapOf(
                "dependencySourceFiles" to dependency.toString(),
                "libraryFiles" to curated.toString(),
                "jarInfer" to "false",
            ),
        )
        assertEquals(JavaNullability.NULLABLE, dependencyVersusCurated.query(noArgMethod, Element.Return))
    }

    private fun gradleRunnerRegistry(): NullabilityBackendRegistry {
        return NullabilityBackendRegistry.default()
            .withProviders(NullAwayNullabilityBackendProvider)
    }

    private fun writeSnapshot(name: String, content: String): Path {
        val path = tempDir.resolve(name)
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
        return path
    }
}
