package io.github.xyzboom.xlint.analysis

import io.github.xyzboom.xlint.compiler.ICompilerEnvContext
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Optional nullability backend backed by NullAway JarInfer.
 *
 * JarInfer is an external JVM bytecode analyzer. XLint discovers JAR/AAR
 * artifacts from [ICompilerEnvContext.classpath], runs JarInfer on a copy in
 * the cache directory, and parses the annotations it writes to the processed
 * archive. The input archive is never modified.
 *
 * If the tool is missing, fails, or an output archive cannot be parsed, the
 * backend keeps returning [JavaNullability.UNKNOWN] so rules preserve their
 * existing platform-type behavior.
 */
class JarInferNullabilityBackend(
    private val options: Map<String, String> = emptyMap(),
    classpath: Collection<Path> = emptyList(),
) : NullabilityBackend {
    private val logger = LoggerFactory.getLogger(JarInferNullabilityBackend::class.java)

    private val executable: Path? = options["executable"]?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
    private val javaExecutable: Path? = options["java"]?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
    private val cacheDir: Path = options["cacheDir"]?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
        ?: Path.of(System.getProperty("java.io.tmpdir"), "xlint-jar-infer")
    private val packageFilter: String = options["package"]?.trim().orEmpty()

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
        val tool = executable
        if (tool == null || !Files.isRegularFile(tool)) {
            logger.warn("JarInfer executable is not configured or does not exist: {}", tool)
            return null
        }
        val output = cacheOutput(input, tool)
        if (Files.isRegularFile(output) && Files.size(output) > 0) {
            return output
        }
        Files.createDirectories(output.parent)
        val command = buildList {
            if (tool.fileName.toString().endsWith(".jar", ignoreCase = true)) {
                add(javaExecutable?.toString() ?: defaultJavaExecutable())
                add("-jar")
                add(tool.toString())
            } else {
                add(tool.toString())
            }
            add("-b")
            add("-i")
            add(input.toString())
            add("-o")
            add(output.toString())
            if (packageFilter.isNotEmpty()) {
                add("-p")
                add(packageFilter)
            }
        }
        val logFile = output.resolveSibling(output.fileName.toString() + ".log")
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(logFile.toFile())
            .start()
        val finished = process.waitFor(5, TimeUnit.MINUTES)
        if (!finished) {
            process.destroyForcibly()
            logger.warn("JarInfer timed out for {}", input)
            return null
        }
        val log = if (Files.exists(logFile)) {
            Files.readString(logFile).takeLast(4096)
        } else {
            ""
        }
        if (process.exitValue() != 0 || !Files.isRegularFile(output) || Files.size(output) == 0L) {
            logger.warn(
                "JarInfer failed for {} with exit code {}: {}",
                input,
                process.exitValue(),
                log.trim(),
            )
            return null
        }
        return output
    }

    private fun cacheOutput(input: Path, tool: Path): Path {
        val key = cacheKey(input, tool)
        val extension = if (input.fileName.toString().endsWith(".aar", ignoreCase = true)) "aar" else "jar"
        val baseName = input.fileName.toString().substringBeforeLast('.')
        return cacheDir.resolve(key).resolve("$baseName.$extension")
    }

    private fun cacheKey(input: Path, tool: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val parts = listOf(
            input.toAbsolutePath().normalize().toString(),
            Files.size(input).toString(),
            Files.getLastModifiedTime(input).toMillis().toString(),
            tool.toAbsolutePath().normalize().toString(),
            tool.fileName.toString(),
            Files.size(tool).toString(),
            Files.getLastModifiedTime(tool).toMillis().toString(),
            packageFilter,
        )
        for (part in parts) {
            digest.update(part.toByteArray())
            digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun defaultJavaExecutable(): String {
        val suffix = if (System.getProperty("os.name").lowercase().contains("windows")) "java.exe" else "java"
        val candidate = Path.of(System.getProperty("java.home"), "bin", suffix)
        return if (Files.isExecutable(candidate)) candidate.toString() else "java"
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
