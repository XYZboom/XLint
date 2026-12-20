package com.github.tnoalex.runner

import io.github.xyzboom.xlint.analysis.Element
import io.github.xyzboom.xlint.analysis.JavaNullability
import io.github.xyzboom.xlint.analysis.NullabilityFact
import io.github.xyzboom.xlint.analysis.Subject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

class NullabilityOverlayClasspathTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `replaces matching jar with cached overlay and leaves others untouched`() {
        val javaDir = tempDir.resolve("java/lib")
        Files.createDirectories(javaDir)
        val source = javaDir.resolve("Lib.java")
        Files.writeString(
            source,
            """
            package lib;
            public class Lib {
                public String nullable() { return null; }
            }
            """.trimIndent(),
        )
        val classesDir = tempDir.resolve("classes")
        Files.createDirectories(classesDir)
        val javac = ToolProvider.getSystemJavaCompiler() ?: error("JDK compiler is required")
        assertEquals(0, javac.run(null, null, null, "-d", classesDir.toString(), source.toString()))
        val jar = tempDir.resolve("lib.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { out ->
            Files.walk(classesDir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { file ->
                    out.putNextEntry(JarEntry(classesDir.relativize(file).toString().replace('\\', '/')))
                    Files.copy(file, out)
                    out.closeEntry()
                }
            }
        }
        val untouched = tempDir.resolve("other.jar")
        JarOutputStream(Files.newOutputStream(untouched)).use { it.finish() }
        val originalHash = sha256(jar)
        val facts = listOf(
            NullabilityFact(
                Subject.JavaMethod("lib/Lib", "nullable", "()Ljava/lang/String;"),
                Element.Return,
                value = JavaNullability.NULLABLE,
            )
        )
        val cache = NullabilityOverlayCache(tempDir.resolve("overlay-cache"))

        val first = NullabilityOverlayClasspath.prepare(
            classpath = listOf(jar, untouched),
            facts = facts,
            cache = cache,
        )
        assertEquals(1, first.overlaidEntries)
        assertEquals(1, first.annotationsWritten)
        assertEquals(0, first.cacheHits)
        assertNotEquals(jar, first.classpath[0])
        assertTrue(Files.isRegularFile(first.classpath[0]))
        assertEquals(untouched, first.classpath[1])
        assertEquals(originalHash, sha256(jar))

        val second = NullabilityOverlayClasspath.prepare(
            classpath = listOf(jar, untouched),
            facts = facts,
            cache = cache,
        )
        assertEquals(1, second.cacheHits)
        assertEquals(first.classpath, second.classpath)
    }

    private fun sha256(path: Path): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(path))
            .joinToString("") { "%02x".format(it) }
    }
}
