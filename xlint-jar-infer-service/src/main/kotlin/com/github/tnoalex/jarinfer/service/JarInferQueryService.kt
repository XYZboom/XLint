package com.github.tnoalex.jarinfer.service

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.uber.nullaway.jarinfer.DefinitelyDerefedParamsDriver
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Persistent helper process for the XLint `jar-infer` backend.
 *
 * The process is started once by XLint and speaks newline-delimited JSON over
 * stdin/stdout. All JarInfer work stays inside this process: running
 * `jar-infer-lib` (WALA) and parsing the annotated output archive into
 * nullability facts. XLint only orchestrates requests and maps returned facts
 * into its query model.
 */
object JarInferQueryService {
    private val gson = Gson()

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
                    val outputFile = File(output)
                    if (!outputFile.isFile || outputFile.length() == 0L) {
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
                    }
                    if (!outputFile.isFile || outputFile.length() == 0L) {
                        error("JarInfer did not write output archive: $output")
                    }
                    Response(ok = true, facts = JarInferAnnotatedArchiveParser.parse(Path.of(output)))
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

internal data class JarInferFactDto(
    val element: String,
    val owner: String,
    val name: String,
    val descriptor: String,
    val index: Int? = null,
    val value: String,
)

private data class Response(
    val ok: Boolean,
    val error: String? = null,
    val facts: List<JarInferFactDto>? = null,
)

internal object JarInferAnnotatedArchiveParser {
    fun parse(archive: Path): List<JarInferFactDto> {
        val name = archive.fileName?.toString()?.lowercase().orEmpty()
        return if (name.endsWith(".aar")) {
            parseAar(archive)
        } else {
            parseJar(archive)
        }
    }

    private fun parseAar(archive: Path): List<JarInferFactDto> {
        ZipFile(archive.toFile()).use { zip ->
            val classesEntry = zip.getEntry("classes.jar") ?: return emptyList()
            val bytes = zip.getInputStream(classesEntry).use { it.readBytes() }
            return parseJarBytes(bytes)
        }
    }

    private fun parseJar(archive: Path): List<JarInferFactDto> {
        ZipFile(archive.toFile()).use { zip ->
            val facts = ArrayList<JarInferFactDto>()
            for (entry in zip.entries()) {
                if (!entry.name.endsWith(".class")) continue
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                facts.addAll(parseClass(bytes))
            }
            return facts
        }
    }

    private fun parseJarBytes(bytes: ByteArray): List<JarInferFactDto> {
        val facts = ArrayList<JarInferFactDto>()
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

    private fun parseClass(bytes: ByteArray): List<JarInferFactDto> {
        val facts = ArrayList<JarInferFactDto>()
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
                                JarInferFactDto(
                                    element = "field",
                                    owner = owner,
                                    name = name,
                                    descriptor = fieldDescriptor,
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
                                if (name != "<init>") {
                                    returnNullability?.let {
                                        facts.add(
                                            JarInferFactDto(
                                                element = "return",
                                                owner = owner,
                                                name = name,
                                                descriptor = descriptor,
                                                value = it,
                                            )
                                        )
                                    }
                                }
                                for ((parameter, value) in parameterNullability) {
                                    facts.add(
                                        JarInferFactDto(
                                            element = "parameter",
                                            owner = owner,
                                            name = name,
                                            descriptor = descriptor,
                                            index = parameter,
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
