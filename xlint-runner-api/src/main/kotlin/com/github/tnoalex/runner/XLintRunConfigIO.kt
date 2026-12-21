package com.github.tnoalex.runner

import com.google.gson.GsonBuilder
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Shared serialization helpers for the build-tool -> runner JSON contract. */
object XLintRunConfigIO {
    private val gson = GsonBuilder().setPrettyPrinting().create()

    fun toJson(config: XLintRunConfig): String = gson.toJson(config)

    fun read(path: Path): XLintRunConfig =
        gson.fromJson(Files.readString(path, StandardCharsets.UTF_8), XLintRunConfig::class.java)

    fun write(config: XLintRunConfig, path: Path) {
        val target = path.toAbsolutePath()
        val parent = target.parent
        if (parent != null) Files.createDirectories(parent)
        val temp = Files.createTempFile(parent ?: Path.of("."), "xlint-run-", ".json")
        try {
            Files.writeString(temp, toJson(config), StandardCharsets.UTF_8)
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            Files.deleteIfExists(temp)
            throw t
        }
    }
}
