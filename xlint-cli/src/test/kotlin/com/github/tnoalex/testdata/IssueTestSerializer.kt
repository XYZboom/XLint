package com.github.tnoalex.testdata

import com.github.tnoalex.issues.Issue
import com.github.tnoalex.issues.common.CircularReferencesIssue
import com.github.tnoalex.issues.unpackingIssue
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import java.nio.file.Path
import java.util.TreeMap

/**
 * JSON helpers shared by the testData framework.
 */
object TestJson {
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    fun canonicalJson(value: Any?): String = gson.toJson(canonicalize(value))

    fun toJson(value: Any?): String = gson.toJson(value)

    fun fromJsonElement(element: JsonElement): Any? {
        return when {
            element.isJsonNull -> null
            element.isJsonObject -> {
                val map = TreeMap<String, Any?>()
                for ((key, value) in element.asJsonObject.entrySet()) {
                    map[key] = fromJsonElement(value)
                }
                map
            }
            element.isJsonArray -> element.asJsonArray.map { fromJsonElement(it) }
            element.isJsonPrimitive -> {
                val primitive = element.asJsonPrimitive
                when {
                    primitive.isBoolean -> primitive.asBoolean
                    primitive.isNumber -> {
                        val raw = primitive.asString
                        if (Regex("-?\\d+").matches(raw)) raw.toLong() else raw.toBigDecimal()
                    }
                    else -> primitive.asString
                }
            }
            else -> throw IllegalArgumentException("Unsupported JSON element: $element")
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun canonicalize(value: Any?): Any? {
        return when {
            value == null -> null
            value is Boolean -> value
            value is Int || value is Long || value is Short || value is Byte -> (value as Number).toLong()
            value is Float -> value.toDouble()
            value is Double -> value
            value is Number -> value
            value is String -> value
            value is Enum<*> -> value.name
            value is Map<*, *> -> {
                val sorted = TreeMap<String, Any?>()
                for ((key, item) in value) {
                    require(key is String) {
                        "JSON object keys must be strings, got ${key?.let { it::class.qualifiedName }}"
                    }
                    sorted[key] = canonicalize(item)
                }
                sorted
            }
            value is Set<*> -> value.map { canonicalize(it) }.sortedBy { gson.toJson(it) }
            value is Iterable<*> -> value.map { canonicalize(it) }
            value is Array<*> -> value.map { canonicalize(it) }
            else -> throw IllegalStateException(
                "Unsupported value type in testData JSON: ${value::class.qualifiedName}"
            )
        }
    }
}

/**
 * Serializes an [Issue] into a stable, JSON-compatible golden structure:
 * `{"type": <qualified class name>, "fields": {...}}`.
 */
object IssueTestSerializer {
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    fun serialize(issue: Issue, testRoot: Path): Map<String, Any?> {
        val root = normalizePath(testRoot.toAbsolutePath().normalize().toString())
        val fields = LinkedHashMap<String, Any?>()

        for ((name, value) in issue.unpackingIssue()) {
            // CircularReferencesIssue exposes refMatrix which contains absolute paths and HashMap order;
            // it is serialized separately in normalized form below.
            if (issue is CircularReferencesIssue && name == "refMatrix") continue
            fields[name] = convertValue(value, root, issue, name)
        }

        fields["affectedFiles"] = issue.affectedFiles
            .map { relativeIfUnderRoot(it, root) }
            .sorted()
        issue.content?.let { fields["content"] = relativeIfUnderRoot(it, root) }

        if (issue is CircularReferencesIssue) {
            fields["refMatrix"] = serializeRefMatrix(issue, root)
        }

        val sortedFields = TreeMap<String, Any?>()
        for ((name, value) in fields) {
            sortedFields[name] = TestJson.canonicalize(value)
        }

        val result = LinkedHashMap<String, Any?>()
        result["type"] = issue::class.qualifiedName ?: issue::class.java.name
        result["fields"] = sortedFields
        return result
    }

    fun toGoldenJson(issueMap: Map<String, Any?>): String {
        val ordered = LinkedHashMap<String, Any?>()
        ordered["type"] = issueMap["type"]
        ordered["fields"] = TestJson.canonicalize(issueMap["fields"])
        return gson.toJson(ordered)
    }

    private fun serializeRefMatrix(issue: CircularReferencesIssue, root: String): Map<String, Any?> {
        val (nodeMap, matrix) = issue.refMatrix
        val indexByRelativePath = HashMap<String, Int>()
        for ((node, index) in nodeMap) {
            val relative = relativeIfUnderRoot(node, root)
            if (indexByRelativePath.put(relative, index) != null) {
                throw IllegalStateException(
                    "CircularReferencesIssue has duplicate relative node path '$relative'"
                )
            }
        }
        val sortedNodes = indexByRelativePath.keys.sorted()
        val sortedMatrix = sortedNodes.map { rowNode ->
            val row = indexByRelativePath.getValue(rowNode)
            sortedNodes.map { colNode ->
                val col = indexByRelativePath.getValue(colNode)
                matrix[row][col]
            }
        }
        val result = LinkedHashMap<String, Any?>()
        result["nodes"] = sortedNodes
        result["matrix"] = sortedMatrix
        return result
    }

    private fun convertValue(value: Any?, root: String, issue: Issue, fieldName: String): Any? {
        return when {
            value == null -> null
            value is String -> relativeIfUnderRoot(value, root)
            value is Boolean || value is Number || value is Enum<*> -> value
            value is Path -> relativeIfUnderRoot(value.toString(), root)
            value is Map<*, *> -> {
                val converted = LinkedHashMap<Any?, Any?>()
                for ((key, item) in value) {
                    if (key !is String) {
                        throw IllegalStateException(
                            "Issue ${issue::class.qualifiedName} field '$fieldName' has non-string map key type " +
                                "${key?.let { it::class.qualifiedName }}; add a serialization rule in IssueTestSerializer"
                        )
                    }
                    converted[key] = convertValue(item, root, issue, "$fieldName.$key")
                }
                converted
            }
            value is Set<*> -> value.map { convertValue(it, root, issue, fieldName) }
            value is Iterable<*> -> value.map { convertValue(it, root, issue, fieldName) }
            value is Array<*> -> value.map { convertValue(it, root, issue, fieldName) }
            else -> throw IllegalStateException(
                "Issue ${issue::class.qualifiedName} field '$fieldName' has unsupported value type " +
                    "${value::class.qualifiedName}; add a serialization rule in IssueTestSerializer"
            )
        }
    }

    private fun normalizePath(path: String): String = path.replace('\\', '/')

    private fun relativeIfUnderRoot(value: String, root: String): String {
        val normalized = normalizePath(value)
        return when {
            normalized == root -> ""
            normalized.startsWith("$root/") -> normalized.substring(root.length + 1)
            else -> value
        }
    }
}
