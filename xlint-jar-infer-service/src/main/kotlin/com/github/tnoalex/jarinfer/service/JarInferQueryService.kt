package com.github.tnoalex.jarinfer.service

import com.uber.nullaway.jarinfer.DefinitelyDerefedParamsDriver
import io.github.xyzboom.xlint.analysis.NULLABILITY_PROPERTY
import io.github.xyzboom.xlint.analysis.XAP_PROTOCOL_VERSION
import io.github.xyzboom.xlint.analysis.XapAnalysisProviderCapabilities
import io.github.xyzboom.xlint.analysis.XapClient
import io.github.xyzboom.xlint.analysis.XapElement
import io.github.xyzboom.xlint.analysis.XapFact
import io.github.xyzboom.xlint.analysis.XapInitializeParams
import io.github.xyzboom.xlint.analysis.XapInitializeResult
import io.github.xyzboom.xlint.analysis.XapQueryParams
import io.github.xyzboom.xlint.analysis.XapQueryResult
import io.github.xyzboom.xlint.analysis.XapServer
import io.github.xyzboom.xlint.analysis.XapServerCapabilities
import io.github.xyzboom.xlint.analysis.XapServerInfo
import io.github.xyzboom.xlint.analysis.XapSnapshotParams
import io.github.xyzboom.xlint.analysis.XapSnapshotResult
import io.github.xyzboom.xlint.analysis.XapSubject
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Persistent XAP query service for the XLint `jar-infer` backend.
 *
 * XLint starts this process once and talks to it using the XLint Analysis
 * Protocol (XAP): JSON-RPC 2.0 over LSP-style `Content-Length` framing,
 * implemented by LSP4J. All JarInfer work stays in this process: running
 * `jar-infer-lib` (WALA), writing/reusing cached processed archives, parsing
 * annotated output, and returning nullability facts.
 */
object JarInferQueryService : XapServer {
    private const val CACHE_FORMAT_VERSION = "xlint-jar-infer-service:xap-1"

    private lateinit var cacheDir: Path
    private var packageFilter: String = ""
    private var initialized: Boolean = false
    private var shutdownRequested: Boolean = false
    private var exitReceived: Boolean = false
    private var archives: List<Path> = emptyList()
    private var cachedFacts: List<XapFact>? = null

    @JvmStatic
    fun main(args: Array<String>) {
        cacheDir = argValue(args, "--cache-dir")?.let { Path.of(it) }
            ?: Path.of(System.getProperty("java.io.tmpdir"), "xlint-jar-infer")
        packageFilter = argValue(args, "--package").orEmpty()

        val protocolOut = System.out
        // JarInfer/WALA diagnostics must not corrupt the XAP protocol stream.
        System.setOut(System.err)
        val executor = Executors.newCachedThreadPool(daemonThreadFactory())
        val launcher = Launcher.Builder<XapClient>()
            .setLocalService(this)
            .setRemoteInterface(XapClient::class.java)
            .setInput(System.`in`)
            .setOutput(protocolOut)
            .setExecutorService(executor)
            .create()
        val listening = launcher.startListening()
        try {
            listening.get()
        } catch (_: Exception) {
        } finally {
            executor.shutdownNow()
        }
        if (exitReceived && !shutdownRequested) {
            kotlin.system.exitProcess(1)
        }
    }

    override fun initialize(params: XapInitializeParams): CompletableFuture<XapInitializeResult> {
        if (params.protocolVersion != XAP_PROTOCOL_VERSION) {
            return invalidParams("Unsupported protocolVersion: ${params.protocolVersion}")
        }
        val classpath = params.initializationOptions?.classpath.orEmpty()
        archives = classpath.mapNotNull { uriToPath(it) }
            .map { it.toAbsolutePath().normalize() }
            .filter { Files.isRegularFile(it) && (it.toString().endsWith(".jar") || it.toString().endsWith(".aar")) }
            .distinct()
        initialized = true
        return CompletableFuture.completedFuture(
            XapInitializeResult(
                capabilities = XapServerCapabilities(
                    analysisProvider = XapAnalysisProviderCapabilities(
                        properties = listOf(NULLABILITY_PROPERTY),
                        elements = listOf("return", "parameter", "field"),
                        languages = listOf("java"),
                        supportsSnapshot = true,
                        supportsQuery = true,
                        requiresBuild = false,
                    )
                ),
                serverInfo = XapServerInfo(name = "xlint-jar-infer-service", version = "0.1"),
            )
        )
    }

    override fun initialized() {
    }

    override fun shutdown(): CompletableFuture<Any?> {
        if (!initialized) return serverNotInitialized()
        shutdownRequested = true
        return CompletableFuture.completedFuture(null)
    }

    override fun exit() {
        exitReceived = true
    }

    override fun snapshot(params: XapSnapshotParams): CompletableFuture<XapSnapshotResult> {
        if (!initialized) return serverNotInitialized()
        validateProperties(params.properties)?.let { return it }
        return CompletableFuture.completedFuture(
            XapSnapshotResult(
                protocolVersion = XAP_PROTOCOL_VERSION,
                facts = facts(),
            )
        )
    }

    override fun query(params: XapQueryParams): CompletableFuture<XapQueryResult> {
        if (!initialized) return serverNotInitialized()
        if (params.property != NULLABILITY_PROPERTY) {
            return invalidParams("Unsupported property: ${params.property}")
        }
        val fact = facts().firstOrNull {
            it.subject == params.subject && it.element == params.element && it.property == params.property
        }
        return CompletableFuture.completedFuture(XapQueryResult(value = fact?.value ?: "unknown"))
    }

    @Synchronized
    private fun facts(): List<XapFact> {
        cachedFacts?.let { return it }
        val result = ArrayList<XapFact>()
        for (archive in archives) {
            try {
                val output = cacheOutput(archive)
                Files.createDirectories(output.parent)
                val outputFile = output.toFile()
                if (!outputFile.isFile || outputFile.length() == 0L) {
                    DefinitelyDerefedParamsDriver().run(
                        archive.toString(),
                        internalPackage(packageFilter),
                        output.toString(),
                        true,
                        false,
                        false,
                        false,
                        false,
                    )
                }
                if (!outputFile.isFile || outputFile.length() == 0L) {
                    System.err.println("JarInfer did not write output archive for $archive")
                    continue
                }
                result.addAll(JarInferAnnotatedArchiveParser.parse(output))
            } catch (t: Throwable) {
                System.err.println("JarInfer failed for $archive: ${t.message ?: t.javaClass.name}")
            }
        }
        cachedFacts = result
        return result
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

    private fun internalPackage(packageName: String): String {
        return if (packageName.isBlank()) "" else "L" + packageName.replace('.', '/')
    }

    private fun uriToPath(uri: String): Path? {
        return runCatching { Path.of(URI(uri)) }.getOrNull()
            ?: runCatching { Path.of(uri) }.getOrNull()
    }

    private fun validateProperties(properties: List<String>): CompletableFuture<XapSnapshotResult>? {
        if (properties.isEmpty()) {
            return invalidParams("properties must contain at least one property")
        }
        val unsupported = properties.firstOrNull { it != NULLABILITY_PROPERTY }
        if (unsupported != null) {
            return invalidParams("Unsupported property: $unsupported")
        }
        return null
    }

    private fun <T> invalidParams(message: String): CompletableFuture<T> {
        return CompletableFuture.failedFuture(
            ResponseErrorException(ResponseError(ResponseErrorCode.InvalidParams, message, null))
        )
    }

    private fun <T> serverNotInitialized(): CompletableFuture<T> {
        return CompletableFuture.failedFuture(
            ResponseErrorException(
                ResponseError(ResponseErrorCode.ServerNotInitialized, "Server not initialized", null)
            )
        )
    }

    private fun argValue(args: Array<String>, name: String): String? {
        val index = args.indexOf(name)
        return if (index >= 0 && index + 1 < args.size) args[index + 1] else null
    }

    private fun daemonThreadFactory(): ThreadFactory = ThreadFactory { runnable ->
        Thread(runnable, "xlint-jar-infer-service").apply { isDaemon = true }
    }
}

internal object JarInferAnnotatedArchiveParser {
    fun parse(archive: Path): List<XapFact> {
        val name = archive.fileName?.toString()?.lowercase().orEmpty()
        return if (name.endsWith(".aar")) {
            parseAar(archive)
        } else {
            parseJar(archive)
        }
    }

    private fun parseAar(archive: Path): List<XapFact> {
        ZipFile(archive.toFile()).use { zip ->
            val classesEntry = zip.getEntry("classes.jar") ?: return emptyList()
            val bytes = zip.getInputStream(classesEntry).use { it.readBytes() }
            return parseJarBytes(bytes)
        }
    }

    private fun parseJar(archive: Path): List<XapFact> {
        ZipFile(archive.toFile()).use { zip ->
            val facts = ArrayList<XapFact>()
            for (entry in zip.entries()) {
                if (!entry.name.endsWith(".class")) continue
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                facts.addAll(parseClass(bytes))
            }
            return facts
        }
    }

    private fun parseJarBytes(bytes: ByteArray): List<XapFact> {
        val facts = ArrayList<XapFact>()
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

    private fun parseClass(bytes: ByteArray): List<XapFact> {
        val facts = ArrayList<XapFact>()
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
                                XapFact(
                                    subject = XapSubject(
                                        language = "java",
                                        kind = "field",
                                        owner = owner,
                                        name = name,
                                        descriptor = fieldDescriptor,
                                    ),
                                    element = XapElement(kind = "field"),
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
                        private var returnNullability: String? = null
                        private val parameterNullability = LinkedHashMap<Int, String>()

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
                                val subject = XapSubject(
                                    language = "java",
                                    kind = "method",
                                    owner = owner,
                                    name = name,
                                    descriptor = descriptor,
                                )
                                if (name != "<init>") {
                                    returnNullability?.let {
                                        facts.add(
                                            XapFact(
                                                subject = subject,
                                                element = XapElement(kind = "return"),
                                                value = it,
                                            )
                                        )
                                    }
                                }
                                for ((parameter, value) in parameterNullability) {
                                    facts.add(
                                        XapFact(
                                            subject = subject,
                                            element = XapElement(kind = "parameter", index = parameter),
                                            value = value,
                                        )
                                    )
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

    private fun nullabilityFromAnnotation(descriptor: String): String? {
        val simpleName = descriptor.removePrefix("L").removeSuffix(";").substringAfterLast('/')
        return when (simpleName) {
            "Nullable", "CheckForNull", "AllowNull" -> "nullable"
            "Nonnull", "NonNull", "NotNull" -> "nonNull"
            else -> null
        }
    }
}
