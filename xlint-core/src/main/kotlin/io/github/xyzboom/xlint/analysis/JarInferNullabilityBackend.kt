package io.github.xyzboom.xlint.analysis

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.github.xyzboom.xlint.compiler.ICompilerEnvContext
import org.slf4j.LoggerFactory
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Optional nullability backend backed by NullAway JarInfer.
 *
 * XLint launches its own long-lived query-service JVM
 * (`xlint-jar-infer-service`). That process loads `jar-infer-lib` in-process,
 * analyzes requested JAR/AAR archives with WALA, parses the annotated output
 * archive, and returns nullability facts over JSON lines. The service is
 * started once per backend and handles multiple archives, so XLint does not pay
 * JVM/WALA startup costs for every JAR.
 *
 * XLint only orchestrates requests and maps returned facts into
 * [NullabilityBackend]. Input archives are never modified. Failures leave
 * declarations [JavaNullability.UNKNOWN] so rules keep their existing
 * platform-type behavior.
 */
class JarInferNullabilityBackend(
    private val options: Map<String, String> = emptyMap(),
    classpath: Collection<Path> = emptyList(),
) : NullabilityBackend {
    private val logger = LoggerFactory.getLogger(JarInferNullabilityBackend::class.java)

    private val cacheDir: Path = options["cacheDir"]?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
        ?: Path.of(System.getProperty("java.io.tmpdir"), "xlint-jar-infer")
    private val packageFilter: String = options["package"]?.trim().orEmpty()

    private val serviceClient = JarInferQueryServiceClient(
        javaExecutable = options["java"]?.takeIf { it.isNotBlank() },
        serviceClasspath = options["serviceClasspath"]?.takeIf { it.isNotBlank() },
        logger = logger,
    )

    private val archives: List<Path> = classpath
        .map { it.toAbsolutePath().normalize() }
        .filter { Files.isRegularFile(it) && it.isJarOrAar() }
        .distinct()

    private val model: JavaNullabilityModel by lazy {
        val facts = ArrayList<NullabilityFact>()
        for (archive in archives) {
            try {
                process(archive)?.let(facts::addAll)
            } catch (e: Exception) {
                logger.warn("JarInfer failed for {}: {}", archive, e.message)
            }
        }
        JavaNullabilityModel.fromSnapshot(NullabilitySnapshot(facts = facts))
    }

    override fun snapshot(): JavaNullabilityModel = model

    override fun query(subject: Subject, element: Element): JavaNullability {
        return model.lookup(subject, element)
    }

    private fun process(input: Path): List<NullabilityFact>? {
        val output = cacheOutput(input)
        Files.createDirectories(output.parent)
        return serviceClient.analyze(input, output, packageFilter)
    }

    private fun cacheOutput(input: Path): Path {
        val key = cacheKey(input)
        val extension = if (input.fileName.toString().endsWith(".aar", ignoreCase = true)) "aar" else "jar"
        val baseName = input.fileName.toString().substringBeforeLast('.')
        return cacheDir.resolve(key).resolve("$baseName.$extension")
    }

    private fun cacheKey(input: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val parts = listOf(
            CACHE_FORMAT_VERSION,
            input.toAbsolutePath().normalize().toString(),
            Files.size(input).toString(),
            Files.getLastModifiedTime(input).toMillis().toString(),
            packageFilter,
        )
        for (part in parts) {
            digest.update(part.toByteArray())
            digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val CACHE_FORMAT_VERSION = "xlint-jar-infer-service:1.0"
    }
}

/**
 * Client for the persistent JarInfer helper process.
 *
 * Requests are newline-delimited JSON objects; the service replies with one
 * JSON line per request containing the nullability facts parsed inside the
 * service process. Keeping the process alive lets multiple classpath archives
 * reuse the same WALA/JarInfer environment.
 */
internal class JarInferQueryServiceClient(
    private val javaExecutable: String?,
    private val serviceClasspath: String?,
    private val logger: org.slf4j.Logger,
) {
    private val gson = Gson()
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private var shutdownHookRegistered = false

    fun analyze(input: Path, output: Path, packageName: String): List<NullabilityFact>? {
        if (!ensureStarted()) return null
        val request = mapOf(
            "input" to input.toAbsolutePath().normalize().toString(),
            "output" to output.toAbsolutePath().normalize().toString(),
            "package" to packageName,
        )
        return try {
            val processWriter = writer ?: return null
            processWriter.write(gson.toJson(request))
            processWriter.newLine()
            processWriter.flush()
            val line = reader?.readLine()
            if (line == null) {
                logger.warn("JarInfer query service terminated before replying for {}", input)
                stop()
                return null
            }
            val response = JsonParser.parseString(line).asJsonObject
            val ok = response.get("ok")?.asBoolean == true
            if (!ok) {
                val error = response.get("error")?.takeUnless { it.isJsonNull }?.asString ?: "unknown error"
                logger.warn("JarInfer failed for {}: {}", input, error)
                return null
            }
            parseFacts(response)
        } catch (e: Exception) {
            logger.warn("JarInfer query service failed for {}: {}", input, e.message)
            stop()
            null
        }
    }

    private fun parseFacts(response: JsonObject): List<NullabilityFact> {
        val facts = response.getAsJsonArray("facts") ?: return emptyList()
        return facts.mapNotNull { element ->
            val obj = element.asJsonObject
            val kind = obj.get("element")?.asString ?: return@mapNotNull null
            val owner = obj.get("owner")?.asString ?: return@mapNotNull null
            val name = obj.get("name")?.asString ?: return@mapNotNull null
            val descriptor = obj.get("descriptor")?.asString ?: return@mapNotNull null
            val value = when (obj.get("value")?.asString) {
                "nullable" -> JavaNullability.NULLABLE
                "nonNull" -> JavaNullability.NONNULL
                else -> return@mapNotNull null
            }
            when (kind) {
                "return" -> NullabilityFact(
                    Subject.JavaMethod(owner, name, descriptor),
                    Element.Return,
                    value = value,
                )

                "parameter" -> {
                    val index = obj.get("index")?.takeUnless { it.isJsonNull }?.asInt
                        ?: return@mapNotNull null
                    NullabilityFact(
                        Subject.JavaMethod(owner, name, descriptor),
                        Element.Parameter(index),
                        value = value,
                    )
                }

                "field" -> NullabilityFact(
                    Subject.JavaField(owner, name, descriptor),
                    Element.Field,
                    value = value,
                )

                else -> null
            }
        }
    }

    private fun ensureStarted(): Boolean {
        if (process?.isAlive == true && writer != null && reader != null) return true
        stop()
        val classpath = serviceClasspath ?: defaultServiceClasspath()
        if (classpath.isBlank()) {
            logger.warn("JarInfer query service classpath is empty")
            return false
        }
        val command = listOf(
            javaExecutable ?: defaultJavaExecutable(),
            "-cp",
            classpath,
            SERVICE_MAIN_CLASS,
        )
        return try {
            val started = ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            process = started
            writer = started.outputStream.bufferedWriter()
            reader = started.inputStream.bufferedReader()
            if (!shutdownHookRegistered) {
                shutdownHookRegistered = true
                Runtime.getRuntime().addShutdownHook(Thread { stop() })
            }
            true
        } catch (e: Exception) {
            logger.warn("Unable to start JarInfer query service: {}", e.message)
            stop()
            false
        }
    }

    private fun stop() {
        runCatching { writer?.close() }
        runCatching { reader?.close() }
        writer = null
        reader = null
        val current = process
        process = null
        if (current != null && current.isAlive) {
            current.destroy()
            runCatching { current.waitFor(2, TimeUnit.SECONDS) }
            if (current.isAlive) current.destroyForcibly()
        }
    }

    private fun defaultJavaExecutable(): String {
        val suffix = if (System.getProperty("os.name").lowercase().contains("windows")) "java.exe" else "java"
        val candidate = Path.of(System.getProperty("java.home"), "bin", suffix)
        return if (Files.isExecutable(candidate)) candidate.toString() else "java"
    }

    private fun defaultServiceClasspath(): String {
        val entries = LinkedHashSet<String>()
        System.getProperty("java.class.path")
            ?.split(File.pathSeparator)
            ?.filter { it.isNotBlank() }
            ?.let(entries::addAll)
        var loader: ClassLoader? = Thread.currentThread().contextClassLoader
        while (loader != null) {
            if (loader is URLClassLoader) {
                for (url in loader.urLs) {
                    if (url.protocol == "file") {
                        runCatching { Path.of(url.toURI()).toString() }.getOrNull()?.let(entries::add)
                    }
                }
            }
            loader = loader.parent
        }
        return entries.joinToString(File.pathSeparator)
    }

    companion object {
        private const val SERVICE_MAIN_CLASS = "com.github.tnoalex.jarinfer.service.JarInferQueryService"
    }
}

object JarInferNullabilityBackendProvider : NullabilityBackendProvider {
    override val id: String = "jar-infer"

    override fun create(options: Map<String, String>): NullabilityBackend {
        return JarInferNullabilityBackend(options)
    }

    override fun create(
        options: Map<String, String>,
        environment: ICompilerEnvContext?,
    ): NullabilityBackend {
        return JarInferNullabilityBackend(options, environment?.classpath.orEmpty())
    }
}

private fun Path.isJarOrAar(): Boolean {
    val name = fileName?.toString()?.lowercase() ?: return false
    return name.endsWith(".jar") || name.endsWith(".aar")
}
