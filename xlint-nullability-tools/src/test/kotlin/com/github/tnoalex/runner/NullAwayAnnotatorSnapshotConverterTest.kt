package com.github.tnoalex.runner

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import javax.tools.ToolProvider

class NullAwayAnnotatorSnapshotConverterTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `converts explicit nullable and nonnull annotations and ignores suppressions`() {
        val sourceDir = tempDir.resolve("src/sample").toFile().apply { mkdirs() }
        val classesDir = tempDir.resolve("classes").toFile().apply { mkdirs() }
        val source = File(sourceDir, "Sample.java")
        source.writeText(
            """
            package sample;

            import java.lang.annotation.ElementType;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            import java.lang.annotation.Target;

            @Retention(RetentionPolicy.RUNTIME)
            @Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
            @interface Nullable {}

            @Retention(RetentionPolicy.RUNTIME)
            @Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
            @interface NonNull {}

            @Retention(RetentionPolicy.RUNTIME)
            @Target({ElementType.FIELD, ElementType.METHOD, ElementType.TYPE_USE})
            @interface NullUnmarked {}

            public class Sample {
                @Nullable Object nullableField;
                @NonNull Object nonNullField;
                @NullUnmarked Object unknownField;
                @SuppressWarnings("NullAway") Object suppressedField;

                @Nullable public Object nullableReturn(@Nullable Object p, @NonNull Object q) {
                    return p;
                }

                @NonNull public String nonNullReturn() {
                    return "";
                }

                @NullUnmarked public Object suppressedByAnnotation() {
                    return null;
                }
            }
            """.trimIndent()
        )
        val compiler = ToolProvider.getSystemJavaCompiler()
        val exit = compiler.run(null, null, null, "-d", classesDir.absolutePath, source.absolutePath)
        assertEquals(0, exit, "javac should compile the test source")

        val result = NullAwayAnnotatorSnapshotConverter.convert(listOf(classesDir))
        val output = File(tempDir.toFile(), "snapshot.json")
        output.writeText(NullAwayAnnotatorSnapshotConverter.convert(listOf(classesDir)).toJson().toString())
        val parsed = JsonParser.parseString(output.readText()).asJsonObject
        assertEquals("0.1", parsed.get("protocolVersion").asString)
        val facts = parsed.getAsJsonArray("facts")

        fun find(name: String, element: String, parameterIndex: Int? = null): String? {
            return facts.map { it.asJsonObject }.firstOrNull { item ->
                val subject = item.getAsJsonObject("subject")
                val el = item.getAsJsonObject("element")
                subject.get("owner").asString == "sample/Sample" &&
                    subject.get("name").asString == name &&
                    el.get("kind").asString == element &&
                    (parameterIndex == null || el.get("index")?.asInt == parameterIndex)
            }?.get("value")?.asString
        }

        assertEquals("nullable", find("nullableField", "field"))
        assertEquals("nonNull", find("nonNullField", "field"))
        assertEquals("nullable", find("nullableReturn", "return"))
        assertEquals("nullable", find("nullableReturn", "parameter", 0))
        assertEquals("nonNull", find("nullableReturn", "parameter", 1))
        assertEquals("nonNull", find("nonNullReturn", "return"))

        assertFalse("unknownField" in result.facts.map { it.name })
        assertFalse("suppressedByAnnotation" in result.facts.map { it.name })
        assertTrue(result.facts.isNotEmpty())
        assertTrue(result.classCount >= 1)
    }

    @Test
    fun `does not invent nonnull facts for unannotated elements in analyzed classes`() {
        val sourceDir = tempDir.resolve("src/sample").toFile().apply { mkdirs() }
        val classesDir = tempDir.resolve("classes").toFile().apply { mkdirs() }
        val source = File(sourceDir, "Analyzed.java")
        source.writeText(
            """
            package sample;

            import java.lang.annotation.ElementType;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            import java.lang.annotation.Target;

            @Retention(RetentionPolicy.RUNTIME)
            @Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
            @interface Nullable {}

            @Retention(RetentionPolicy.RUNTIME)
            @Target({ElementType.FIELD, ElementType.METHOD, ElementType.TYPE, ElementType.TYPE_USE})
            @interface NullUnmarked {}

            public class Analyzed {
                Object unannotatedField;
                @Nullable Object nullableField;
                @SuppressWarnings("NullAway") Object suppressedField;
                int primitiveField;

                public Object unannotatedReturn(Object unannotatedParam, @Nullable Object nullableParam) {
                    return unannotatedParam;
                }

                @NullUnmarked public Object unmarkedReturn() { return null; }
            }
            """.trimIndent()
        )
        val other = File(sourceDir, "Unanalyzed.java")
        other.writeText(
            """
            package sample;
            public class Unanalyzed {
                Object unannotatedField;
                public Object unannotatedReturn() { return unannotatedField; }
            }
            """.trimIndent()
        )
        val compiler = ToolProvider.getSystemJavaCompiler()
        val exit = compiler.run(
            null, null, null,
            "-d", classesDir.absolutePath,
            source.absolutePath, other.absolutePath,
        )
        assertEquals(0, exit)

        val analyzedFile = File(tempDir.toFile(), "class_records.tsv")
        analyzedFile.writeText("class\tpath\nsample.Analyzed\t/analyzed\n")
        val analyzed = NullAwayAnnotatorSnapshotConverter.readAnalyzedClasses(listOf(analyzedFile))
        assertEquals(setOf("sample/Analyzed"), analyzed)

        val result = NullAwayAnnotatorSnapshotConverter.convert(listOf(classesDir), analyzed)

        fun find(owner: String, name: String, element: String, parameterIndex: Int? = null): String? {
            return result.facts.firstOrNull { fact ->
                fact.owner == owner &&
                    fact.name == name &&
                    fact.elementKind == element &&
                    (parameterIndex == null || fact.parameterIndex == parameterIndex)
            }?.value
        }

        assertNull(find("sample/Analyzed", "unannotatedField", "field"))
        assertEquals("nullable", find("sample/Analyzed", "nullableField", "field"))
        assertNull(find("sample/Analyzed", "unannotatedReturn", "return"))
        assertNull(find("sample/Analyzed", "unannotatedReturn", "parameter", 0))
        assertEquals("nullable", find("sample/Analyzed", "unannotatedReturn", "parameter", 1))

        assertFalse("primitiveField" in result.facts.map { it.name })
        assertFalse("unmarkedReturn" in result.facts.map { it.name })
        assertFalse("unannotatedField" in result.facts.filter { it.owner == "sample/Unanalyzed" }.map { it.name })
        assertFalse("unannotatedReturn" in result.facts.filter { it.owner == "sample/Unanalyzed" }.map { it.name })
    }

}
