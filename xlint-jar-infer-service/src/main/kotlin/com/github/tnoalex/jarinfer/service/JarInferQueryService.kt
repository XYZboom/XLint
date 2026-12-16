package com.github.tnoalex.jarinfer.service

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.uber.nullaway.jarinfer.DefinitelyDerefedParamsDriver
import java.io.File

/**
 * Persistent helper process for the XLint `jar-infer` backend.
 *
 * The process is started once by XLint and speaks newline-delimited JSON over
 * stdin/stdout. Keeping JarInfer in a long-lived JVM lets XLint analyze
 * multiple classpath JAR/AAR files without paying JVM and WALA startup costs
 * for every archive.
 */
object JarInferQueryService {
    private val gson = Gson()

    private data class Response(
        val ok: Boolean,
        val error: String? = null,
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val protocolOut = System.out
        // JarInfer/WALA may write diagnostics to stdout; keep protocol stdout clean.
        System.setOut(System.err)
        protocolOut.bufferedWriter().use { writer ->
            while (true) {
                val line = readlnOrNull() ?: break
                if (line.isBlank()) continue
                val response = try {
                    val json = JsonParser.parseString(line).asJsonObject
                    val input = json.get("input").asString
                    val output = json.get("output").asString
                    val packageName = json.get("package")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
                    val internalPackage = if (packageName.isBlank()) {
                        ""
                    } else {
                        "L" + packageName.replace('.', '/')
                    }
                    ensureParent(output)
                    DefinitelyDerefedParamsDriver().run(
                        input,
                        internalPackage,
                        output,
                        true,
                        false,
                        false,
                        false,
                        false,
                    )
                    if (!File(output).isFile || File(output).length() == 0L) {
                        error("JarInfer did not write output archive: $output")
                    }
                    Response(ok = true)
                } catch (t: Throwable) {
                    Response(ok = false, error = t.message ?: t.javaClass.name)
                }
                writer.write(gson.toJson(response))
                writer.newLine()
                writer.flush()
            }
        }
    }

    private fun ensureParent(output: String) {
        File(output).parentFile?.mkdirs()
    }
}
