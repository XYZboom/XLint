package io.github.xyzboom.xlint.analysis

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Adapter from an offline XAP snapshot JSON file to XLint's nullability model.
 *
 * Backends own the user-facing analyzer identity (for example `nullaway`);
 * this adapter only knows how to read a [NullabilitySnapshot] JSON input.
 * An unconfigured adapter yields an empty snapshot; an explicitly configured
 * `file` that is missing, unreadable or has an invalid path fails with
 * [IllegalArgumentException]. Malformed snapshot content is reported and
 * yields an empty/partial snapshot so unmatched declarations remain
 * [JavaNullability.UNKNOWN] and preserve XLint's platform-type fallback.
 */
interface NullabilityModelAdapter {
    fun loadSnapshot(): NullabilitySnapshot
}

class SnapshotFileAdapter(
    private val options: Map<String, String> = emptyMap(),
) : NullabilityModelAdapter {
    private val logger = LoggerFactory.getLogger(SnapshotFileAdapter::class.java)

    override fun loadSnapshot(): NullabilitySnapshot {
        val rawPath = options["file"]?.trim().orEmpty()
        if (rawPath.isEmpty()) {
            if (options.containsKey("file")) {
                throw IllegalArgumentException(
                    "Configured snapshot file option 'file' must not be blank"
                )
            }
            logger.warn("Snapshot file adapter requires a non-empty 'file' option; returning empty snapshot")
            return NullabilitySnapshot()
        }
        val path = runCatching { Path.of(rawPath).toAbsolutePath().normalize() }
            .getOrElse {
                throw IllegalArgumentException("Invalid snapshot file path '$rawPath': ${it.message}", it)
            }
        if (!Files.isRegularFile(path)) {
            throw IllegalArgumentException(
                "Configured snapshot file does not exist or is not a regular file: $path"
            )
        }
        val text = try {
            Files.readString(path, StandardCharsets.UTF_8)
        } catch (e: Exception) {
            throw IllegalArgumentException("Unable to read snapshot file '$path': ${e.message}", e)
        }
        return SnapshotFileParser.parse(text, logger)
    }
}

internal object SnapshotFileParser {
    fun parse(text: String, logger: Logger): NullabilitySnapshot {
        val root = try {
            JsonParser.parseString(text)
        } catch (e: Exception) {
            logger.warn("Unable to parse nullability snapshot JSON: {}", e.message)
            return NullabilitySnapshot()
        }
        val rootObject = root.asJsonObjectOrNull()
        if (rootObject == null) {
            logger.warn("Nullability snapshot JSON root must be an object")
            return NullabilitySnapshot()
        }
        val version = rootObject.stringOrNull(SnapshotJsonFields.PROTOCOL_VERSION)
        if (version != ANALYSIS_PROTOCOL_VERSION) {
            logger.warn(
                "Unsupported nullability snapshot protocolVersion '{}'; expected '{}'",
                version,
                ANALYSIS_PROTOCOL_VERSION,
            )
            return NullabilitySnapshot()
        }
        val factsElement = rootObject.get(SnapshotJsonFields.FACTS)
        if (factsElement == null || factsElement.isJsonNull) {
            logger.warn("Nullability snapshot is missing 'facts'; returning empty snapshot")
            return NullabilitySnapshot(protocolVersion = version)
        }
        if (!factsElement.isJsonArray) {
            logger.warn("Nullability snapshot 'facts' field must be an array")
            return NullabilitySnapshot(protocolVersion = version)
        }
        val facts = ArrayList<NullabilityFact>()
        factsElement.asJsonArray.forEachIndexed { index, element ->
            val factObject = element.asJsonObjectOrNull()
            if (factObject == null) {
                logger.warn("Skipping nullability snapshot fact #{}: fact must be an object", index)
                return@forEachIndexed
            }
            parseFact(factObject, index, logger)?.let(facts::add)
        }
        return NullabilitySnapshot(protocolVersion = version, facts = facts)
    }

    private fun parseFact(
        factObject: JsonObject,
        index: Int,
        logger: Logger,
    ): NullabilityFact? {
        val subjectObject = factObject.objectOrNull(SnapshotJsonFields.SUBJECT)
        if (subjectObject == null) {
            logger.warn("Skipping nullability snapshot fact #{}: missing or non-object 'subject'", index)
            return null
        }
        val subject = parseSubject(subjectObject, index, logger) ?: return null
        val elementObject = factObject.objectOrNull(SnapshotJsonFields.ELEMENT)
        if (elementObject == null) {
            logger.warn("Skipping nullability snapshot fact #{}: missing or non-object 'element'", index)
            return null
        }
        val element = parseElement(elementObject, index, logger) ?: return null
        val property = factObject.stringOrNull(SnapshotJsonFields.PROPERTY)
        if (property == null) {
            logger.warn("Skipping nullability snapshot fact #{}: missing 'property'", index)
            return null
        }
        if (property != NULLABILITY_PROPERTY) {
            logger.warn(
                "Skipping nullability snapshot fact #{}: unsupported property '{}'",
                index,
                property,
            )
            return null
        }
        val rawValue = factObject.stringOrNull(SnapshotJsonFields.VALUE)
        val value = JavaNullability.entries.firstOrNull {
            it.wireValue.equals(rawValue, ignoreCase = true)
        }
        if (value == null) {
            logger.warn(
                "Skipping nullability snapshot fact #{}: invalid value '{}'",
                index,
                rawValue,
            )
            return null
        }
        if (value == JavaNullability.UNKNOWN) {
            // Unknown facts are equivalent to omitted facts.
            return null
        }
        return NullabilityFact(
            subject = subject,
            element = element,
            property = property,
            value = value,
        )
    }

    private fun parseSubject(
        subjectObject: JsonObject,
        index: Int,
        logger: Logger,
    ): Subject? {
        val language = subjectObject.stringOrNull(SnapshotJsonFields.LANGUAGE)
        if (language == null || !language.equals("java", ignoreCase = true)) {
            logger.warn(
                "Skipping nullability snapshot fact #{}: unsupported subject language '{}'",
                index,
                language,
            )
            return null
        }
        val kind = subjectObject.stringOrNull(SnapshotJsonFields.KIND)
        return when (kind) {
            "method" -> {
                val owner = subjectObject.requiredString(SnapshotJsonFields.OWNER, index, logger) ?: return null
                val name = subjectObject.requiredString(SnapshotJsonFields.NAME, index, logger) ?: return null
                val descriptor = subjectObject.requiredString(SnapshotJsonFields.DESCRIPTOR, index, logger) ?: return null
                Subject.JavaMethod(owner = owner, name = name, descriptor = descriptor)
            }
            "field" -> {
                val owner = subjectObject.requiredString(SnapshotJsonFields.OWNER, index, logger) ?: return null
                val name = subjectObject.requiredString(SnapshotJsonFields.NAME, index, logger) ?: return null
                val descriptor = subjectObject.requiredString(SnapshotJsonFields.DESCRIPTOR, index, logger) ?: return null
                Subject.JavaField(owner = owner, name = name, descriptor = descriptor)
            }
            SnapshotJsonFields.POSITION -> {
                val uri = subjectObject.requiredString(SnapshotJsonFields.URI, index, logger) ?: return null
                val position = subjectObject.objectOrNull(SnapshotJsonFields.POSITION)
                val line = position?.intOrNull(SnapshotJsonFields.LINE)
                val character = position?.intOrNull(SnapshotJsonFields.CHARACTER)
                if (line == null || character == null || line < 0 || character < 0) {
                    logger.warn(
                        "Skipping nullability snapshot fact #{}: position subject needs non-negative 'line' and 'character'",
                        index,
                    )
                    return null
                }
                Subject.Position(
                    language = language.lowercase(),
                    uri = uri,
                    line = line,
                    character = character,
                )
            }
            else -> {
                logger.warn(
                    "Skipping nullability snapshot fact #{}: unsupported subject kind '{}'",
                    index,
                    kind,
                )
                null
            }
        }
    }

    private fun parseElement(
        elementObject: JsonObject,
        index: Int,
        logger: Logger,
    ): Element? {
        return when (val kind = elementObject.stringOrNull(SnapshotJsonFields.KIND)) {
            "return" -> Element.Return
            "field" -> Element.Field
            "parameter" -> {
                val parameterIndex = elementObject.intOrNull(SnapshotJsonFields.INDEX)
                if (parameterIndex == null || parameterIndex < 0) {
                    logger.warn(
                        "Skipping nullability snapshot fact #{}: parameter element needs a non-negative 'index'",
                        index,
                    )
                    null
                } else {
                    Element.Parameter(parameterIndex)
                }
            }
            else -> {
                logger.warn(
                    "Skipping nullability snapshot fact #{}: unsupported element kind '{}'",
                    index,
                    kind,
                )
                null
            }
        }
    }

    private fun JsonObject.requiredString(
        name: String,
        index: Int,
        logger: Logger,
    ): String? {
        val value = stringOrNull(name)
        if (value.isNullOrEmpty()) {
            logger.warn("Skipping nullability snapshot fact #{}: missing '{}'", index, name)
            return null
        }
        return value
    }

    private fun JsonObject.stringOrNull(name: String): String? {
        val element = get(name) ?: return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return null
        return element.asString
    }

    private fun JsonObject.objectOrNull(name: String): JsonObject? {
        return get(name)?.asJsonObjectOrNull()
    }

    private fun JsonObject.intOrNull(name: String): Int? {
        val element = get(name) ?: return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
        val value = element.asDouble
        val intValue = element.asInt
        if (value != intValue.toDouble()) return null
        return intValue
    }

    private fun JsonElement.asJsonObjectOrNull(): JsonObject? {
        return if (isJsonObject) asJsonObject else null
    }
}
