package io.github.xyzboom.xlint.analysis

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.github.xyzboom.xlint.compiler.ICompilerEnvContext
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.slf4j.LoggerFactory
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Optional nullability backend backed by NullAway JarInfer.
 *
 * XLint launches its own long-lived query-service JVM
 * (`xlint-jar-infer-service`). That process loads `jar-infer-lib` in-process and
 * analyzes requested JAR/AAR files with WALA. The service is started once per
 * backend and handles multiple archives over stdin/stdout JSON lines, so XLint
 * does not pay JVM/WALA startup costs for every JAR.
 *
 * XLint parses the annotated archives written by the service into protocol
 * facts and exposes them through [NullabilityBackend]. Input archives are never
 * modified. Failures leave declarations [JavaNullability.UNKNOWN] so rules keep
 * their existing platform-type behavior.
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
                val annotated = process(archive) ?: continue
                facts.addAll(JarInferAnnotatedArchiveParser.parse(annotated))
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

    private fun process(input: Path): Path? {
        val output = cacheOutput(input)
        if (Files.isRegularFile(output) && Files.size(output) > 0) {
            return output
        }
        Files.createDirectories(output.parent)
        return if (serviceClient.analyze(input, output, packageFilter)) {
            output
        } else {
            null
        }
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
 * JSON line per request. Keeping the process alive lets multiple classpath
 * archives reuse the same WALA/JarInfer environment.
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

    fun analyze(input: Path, output: Path, packageName: String): Boolean {
        if (!ensureStarted()) return false
        val request = mapOf(
            "input" to input.toAbsolutePath().normalize().toString(),
            "output" to output.toAbsolutePath().normalize().toString(),
            "package" to packageName,
        )
        return try {
            val processWriter = writer ?: return false
            processWriter.write(gson.toJson(request))
            processWriter.newLine()
            processWriter.flush()
            val line = reader?.readLine()
            if (line == null) {
                logger.warn("JarInfer query service terminated before replying for {}", input)
                stop()
                return false
            }
            val response = JsonParser.parseString(line).asJsonObject
            val ok = response.get("ok")?.asBoolean == true
            if (!ok) {
                val error = response.get("error")?.takeUnless { it.isJsonNull }?.asString ?: "unknown error"
                logger.warn("JarInfer failed for {}: {}", input, error)
                return false
            }
            val outputFile = output.toFile()
            if (!outputFile.isFile || outputFile.length() == 0L) {
                logger.warn("JarInfer did not produce an output archive for {}", input)
                return false
            }
            true
        } catch (e: Exception) {
            logger.warn("JarInfer query service failed for {}: {}", input, e.message)
            stop()
            false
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

internal object JarInferAnnotatedArchiveParser {
    fun parse(archive: Path): List<NullabilityFact> {
        val name = archive.fileName?.toString()?.lowercase().orEmpty()
        return if (name.endsWith(".aar")) {
            parseAar(archive)
        } else {
            parseJar(archive)
        }
    }

    private fun parseAar(archive: Path): List<NullabilityFact> {
        ZipFile(archive.toFile()).use { zip ->
            val classesEntry = zip.getEntry("classes.jar") ?: return emptyList()
            val bytes = zip.getInputStream(classesEntry).use { it.readBytes() }
            return parseJarBytes(bytes)
        }
    }

    private fun parseJar(archive: Path): List<NullabilityFact> {
        ZipFile(archive.toFile()).use { zip ->
            val facts = ArrayList<NullabilityFact>()
            for (entry in zip.entries()) {
                if (!entry.name.endsWith(".class")) continue
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                facts.addAll(parseClass(bytes))
            }
            return facts
        }
    }

    private fun parseJarBytes(bytes: ByteArray): List<NullabilityFact> {
        val facts = ArrayList<NullabilityFact>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.name.endsWith(".class")) continue
                val classBytes = ByteArrayOutputStream().also { out -> zip.copyTo(out) }.toByteArray()
                facts.addAll(parseClass(classBytes))
            }
        }
        return facts
    }

    private fun parseClass(bytes: ByteArray): List<NullabilityFact> {
        val facts = ArrayList<NullabilityFact>()
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.ASM9) {
                private lateinit var owner: String

                override fun visit(
                    version: Int,
                    access: Int,
                    name: String,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    owner = name
                }

                override fun visitField(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor {
                    val fieldDescriptor = descriptor
                    return object : FieldVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                            val value = nullabilityFromAnnotation(descriptor) ?: return null
                            facts.add(
                                NullabilityFact(
                                    Subject.JavaField(owner, name, descriptor = fieldDescriptor),
                                    Element.Field,
                                    value = value,
                                )
                            )
                            return null
                        }
                    }
                }

                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor {
                    return object : MethodVisitor(Opcodes.ASM9) {
                        private var returnNullability: JavaNullability? = null
                        private val parameterNullability = LinkedHashMap<Int, JavaNullability>()

                        override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                            nullabilityFromAnnotation(descriptor)?.let { returnNullability = it }
                            return null
                        }

                        override fun visitParameterAnnotation(
                            parameter: Int,
                            descriptor: String,
                            visible: Boolean,
                        ): AnnotationVisitor? {
                            nullabilityFromAnnotation(descriptor)?.let {
                                parameterNullability.putIfAbsent(parameter, it)
                            }
                            return null
                        }

                        override fun visitEnd() {
                            if (name != "<clinit>") {
                                val subject = Subject.JavaMethod(owner, name, descriptor)
                                if (name != "<init>") {
                                    returnNullability?.let {
                                        facts.add(NullabilityFact(subject, Element.Return, value = it))
                                    }
                                }
                                for ((parameter, value) in parameterNullability) {
                                    facts.add(NullabilityFact(subject, Element.Parameter(parameter), value = value))
                                }
                            }
                        }
                    }
                }
            },
            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
        return facts
    }

    private fun nullabilityFromAnnotation(descriptor: String): JavaNullability? {
        val simpleName = descriptor.removePrefix("L").removeSuffix(";").substringAfterLast('/')
        return when (simpleName) {
            "Nullable", "CheckForNull", "AllowNull" -> JavaNullability.NULLABLE
            "Nonnull", "NonNull", "NotNull" -> JavaNullability.NONNULL
            else -> null
        }
    }
}
