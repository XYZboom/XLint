package io.github.xyzboom.xlint

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class LegacyQueryRemovalTest {
    @Test
    fun `production sources contain no legacy query or XAP protocol symbols`() {
        var root = Path.of("").toAbsolutePath()
        while (!Files.exists(root.resolve("settings.gradle.kts")) && root.parent != null) root = root.parent
        val forbidden = listOf(
            "NullabilityBackendRegistry",
            "NullabilityQueryClient",
            "queryNullability",
            "useNullabilityQuery",
            "XapProtocol",
            "NullabilitySnapshotJson",
            "SnapshotFileAdapter",
            "JavaNullabilityModel",
        )
        val found = ArrayList<String>()
        Files.walk(root).use { stream ->
            stream.filter { path ->
                val s = path.toString().replace('\\', '/')
                Files.isRegularFile(path) && s.contains("/src/main/kotlin/") && s.endsWith(".kt") &&
                    !s.contains("xlint-jar-infer-service/")
            }.forEach { file ->
                val text = Files.readString(file)
                for (token in forbidden) {
                    if (text.contains(token)) found.add("${root.relativize(file)}: $token")
                }
            }
        }
        assertTrue(found.isEmpty(), "legacy query/protocol symbols remain: $found")
    }
}
