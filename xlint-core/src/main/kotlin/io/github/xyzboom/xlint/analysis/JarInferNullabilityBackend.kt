package io.github.xyzboom.xlint.analysis

import io.github.xyzboom.xlint.compiler.ICompilerEnvContext
import org.eclipse.lsp4j.jsonrpc.Launcher
import org.slf4j.LoggerFactory
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit

/**
 * Optional nullability backend backed by NullAway JarInfer.
 *
 * XLint launches its own query-service JVM (`xlint-jar-infer-service`) and
 * communicates with it using XLint Analysis Protocol (XAP): JSON-RPC 2.0 over
 * LSP-style Content-Length framing, implemented with LSP4J. The service
 * processes all classpath JAR/AAR archives using `jar-infer-lib` and parses the
 * annotated output inside the service process. XLint only orchestrates the XAP
 * session and maps returned facts into [NullabilityBackend].
 *
 * Input archives are never modified. Failures leave declarations
 * [JavaNullability.UNKNOWN] so rules keep their existing platform-type
 * behavior.
 */
class JarInferNullabilityBackend(
    private val options: Map<String, String> = emptyMap(),
    classpath: Collection<Path> = emptyList(),
) : NullabilityBackend {
    private val logger = LoggerFactory.getLogger(JarInferNullabilityBackend::class.java)

    private val cacheDir: Path = options["cacheDir"]?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
        ?: Path.of(System.getProperty("java.io.tmpdir"), "xlint-jar-infer")
    private val packageFilter: String = options["package"]?.trim().orEmpty()
    private val javaExecutable: String? = options["java"]?.takeIf { it.isNotBlank() }
    private val serviceClasspath: String? = options["serviceClasspath"]?.takeIf { it.isNotBlank() }

    private val archives: List<Path> = classpath
        .map { it.toAbsolutePath().normalize() }
        .filter { Files.isRegularFile(it) && it.isJarOrAar() }
        .distinct()

    private val model: JavaNullabilityModel by lazy {
        val facts = if (archives.isEmpty()) {
            emptyList()
        } else {
            JarInferQueryServiceClient(
                javaExecutable = javaExecutable,
                serviceClasspath = serviceClasspath,
                cacheDir = cacheDir,
                packageFilter = packageFilter,
                logger = logger,
            ).snapshot(archives) ?: emptyList()
        }
        JavaNullabilityModel.fromSnapshot(NullabilitySnapshot(facts = facts))
    }

    override fun snapshot(): JavaNullabilityModel = model

    override fun query(subject: Subject, element: Element): JavaNullability {
        return model.lookup(subject, element)
    }
}

/**
 * XAP client for the persistent JarInfer helper process.
 *
 * LSP4J handles Content-Length framing, JSON-RPC envelopes, lifecycle
 * serialization and message dispatch. One service process handles all
 * classpath archives during one snapshot request.
 */
internal class JarInferQueryServiceClient(
    private val javaExecutable: String?,
    private val serviceClasspath: String?,
    private val cacheDir: Path,
    private val packageFilter: String,
    private val logger: org.slf4j.Logger,
) {
    fun snapshot(archives: List<Path>): List<NullabilityFact>? {
        if (archives.isEmpty()) return emptyList()
        val process = startServiceProcess() ?: return null
        val executor = Executors.newCachedThreadPool(daemonThreadFactory())
        val launcher = Launcher.Builder<XapServer>()
            .setLocalService(object : XapClient {})
            .setRemoteInterface(XapServer::class.java)
            .setInput(process.inputStream)
            .setOutput(process.outputStream)
            .setExecutorService(executor)
            .create()
        val server = launcher.remoteProxy
        val listening = launcher.startListening()
        return try {
            val initializeResult = server.initialize(
                XapInitializeParams(
                    protocolVersion = XAP_PROTOCOL_VERSION,
                    capabilities = mapOf(
                        "analysis" to mapOf("properties" to listOf(NULLABILITY_PROPERTY))
                    ),
                    initializationOptions = XapInitializationOptions(
                        language = "java",
                        sourceRoots = emptyList(),
                        classpath = archives.map { it.toUri().toString() },
                    ),
                )
            ).get(30, TimeUnit.SECONDS)
            val provider = initializeResult.capabilities.analysisProvider
            if (NULLABILITY_PROPERTY !in provider.properties || !provider.supportsSnapshot) {
                logger.warn("JarInfer query service does not advertise nullability snapshot support")
                return null
            }
            server.initialized()
            val snapshot = server.snapshot(
                XapSnapshotParams(properties = listOf(NULLABILITY_PROPERTY))
            ).get(5, TimeUnit.MINUTES)
            snapshot.facts.mapNotNull { it.toNullabilityFact() }
        } catch (e: Exception) {
            logger.warn("JarInfer XAP query failed: {}", e.message)
            null
        } finally {
            runCatching { server.shutdown().get(10, TimeUnit.SECONDS) }
            runCatching { server.exit() }
            runCatching { process.outputStream.close() }
            runCatching { process.inputStream.close() }
            process.destroy()
            runCatching { process.waitFor(2, TimeUnit.SECONDS) }
            if (process.isAlive) process.destroyForcibly()
            executor.shutdownNow()
            listening.cancel(true)
        }
    }

    private fun startServiceProcess(): Process? {
        val classpath = serviceClasspath ?: defaultServiceClasspath()
        if (classpath.isBlank()) {
            logger.warn("JarInfer query service classpath is empty")
            return null
        }
        val command = mutableListOf(
            javaExecutable ?: defaultJavaExecutable(),
            "-cp",
            classpath,
            SERVICE_MAIN_CLASS,
        )
        command += listOf("--cache-dir", cacheDir.toAbsolutePath().normalize().toString())
        if (packageFilter.isNotEmpty()) {
            command += listOf("--package", packageFilter)
        }
        return try {
            ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start()
        } catch (e: Exception) {
            logger.warn("Unable to start JarInfer query service: {}", e.message)
            null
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

    private fun daemonThreadFactory(): ThreadFactory = ThreadFactory { runnable ->
        Thread(runnable, "xlint-jar-infer-xap").apply { isDaemon = true }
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
