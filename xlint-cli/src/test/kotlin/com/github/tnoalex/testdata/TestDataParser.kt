package com.github.tnoalex.testdata

import com.github.tnoalex.issues.ConfidenceLevel
import com.google.gson.JsonParser
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

class TestDataParseException(message: String) : RuntimeException(message)

data class TestDataDirectives(
    val processorFqcn: String,
    val confidence: ConfidenceLevel = ConfidenceLevel.DEFAULT,
    val languageVersion: String? = null,
    val apiVersion: String? = null,
    val jvmTarget: String? = null,
)

data class TestDataSourceFile(
    val relativePath: String,
    val content: String,
    val startOffset: Int,
    val endOffset: Int,
)

/**
 * An expected issue. Its anchor is a short marker in a logical source file
 * (`// EXPECT: <id>` on the issue line or `// EXPECT-FILE: <id>` for file-level issues), and
 * its full expectation is defined in the terminal `// EXPECTATIONS:` block:
 *
 * ```
 * // EXPECTATIONS:
 * // 1: NullablePassedToPlatformParamIssue calledFunctionName=func1 parameterIndex=0
 * ```
 *
 * Line numbers come from the marker position; test authors never write line numbers.
 */
data class ExpectedIssue(
    val file: String,
    val line: Int?,
    val typeName: String,
    val fields: Map<String, Any?>,
    val origin: String,
)

data class TestCaseData(
    val file: Path,
    val directives: TestDataDirectives,
    val sources: List<TestDataSourceFile>,
    val expected: List<ExpectedIssue>,
    val rawText: String,
    val expectationsBlockOffset: Int?,
)

/**
 * Parses a data-driven XLint test data file.
 *
 * Format: top-level directives, one or more `// FILE:` sections, then an optional terminal
 * `// EXPECTATIONS:` block. Structural lines and directives are only recognized at column 0.
 */
object TestDataParser {
    private val DIRECTIVE_REGEX = Regex("^//\\s*([A-Z][A-Z0-9_]*)\\s*:(.*)$")
    private val MARKER_REGEX = Regex("//\\s*(EXPECT-FILE|EXPECT)\\s*:")
    private val ANCHOR_REGEX = Regex("//\\s*EXPECT-ANCHOR\\s*:\\s*([A-Za-z_][A-Za-z0-9_-]*)")
    private val STRIP_REGEX = Regex("//\\s*(?:EXPECT(?:-FILE)?|EXPECT-ANCHOR)\\s*:")
    private const val FILE_PREFIX = "// FILE:"
    private const val EXPECTATIONS_MARKER = "// EXPECTATIONS:"

    private data class Line(val text: String, val startOffset: Int)
    private data class MarkerDefinition(val typeName: String, val fields: Map<String, Any?>)

    fun parse(file: Path): TestCaseData {
        val text = Files.readString(file, StandardCharsets.UTF_8)
        val lines = splitLines(text)

        fun fail(lineIndex: Int, message: String): Nothing {
            val lineNo = if (lineIndex in lines.indices) lineIndex + 1 else lines.size
            throw TestDataParseException("$file:$lineNo: $message")
        }

        val processor = mutableListOf<String>()
        var confidence: ConfidenceLevel? = null
        var languageVersion: String? = null
        var apiVersion: String? = null
        var jvmTarget: String? = null
        val seenDirectives = mutableSetOf<String>()

        val sources = ArrayList<TestDataSourceFile>()
        val seenPaths = mutableSetOf<String>()
        var currentPath: String? = null
        var currentContentStart = 0
        var expectationsBlockLineIndex = -1
        var expectationsBlockOffset: Int? = null

        fun closeCurrentSource(endOffset: Int) {
            val path = currentPath ?: return
            sources.add(
                TestDataSourceFile(
                    relativePath = path,
                    content = text.substring(currentContentStart, endOffset),
                    startOffset = currentContentStart,
                    endOffset = endOffset,
                )
            )
            currentPath = null
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val raw = line.text

            if (raw.trimEnd() == EXPECTATIONS_MARKER) {
                if (currentPath == null && sources.isEmpty()) {
                    fail(i, "$EXPECTATIONS_MARKER must come after at least one $FILE_PREFIX section")
                }
                closeCurrentSource(line.startOffset)
                expectationsBlockLineIndex = i
                expectationsBlockOffset = line.startOffset
                break
            }

            if (raw.startsWith(FILE_PREFIX)) {
                closeCurrentSource(line.startOffset)
                val path = raw.removePrefix(FILE_PREFIX).trim()
                validatePath(file, i, path, seenPaths)
                currentPath = path
                currentContentStart = lines.getOrNull(i + 1)?.startOffset ?: text.length
                i++
                continue
            }

            if (currentPath == null) {
                // Top directive section
                if (raw.isBlank()) {
                    i++
                    continue
                }
                val match = DIRECTIVE_REGEX.matchEntire(raw)
                if (match == null) {
                    if (raw.startsWith("//")) {
                        i++
                        continue
                    }
                    fail(i, "unexpected content before the first $FILE_PREFIX section: ${raw.take(80)}")
                }
                val key = match.groupValues[1]
                val value = match.groupValues[2].trim()
                if (key == "MODULE") {
                    fail(i, "multi-module (`// MODULE:`) test data is not supported yet")
                }
                if (!seenDirectives.add(key)) {
                    fail(i, "duplicate directive // $key:")
                }
                when (key) {
                    "PROCESSOR" -> {
                        if (value.isEmpty()) fail(i, "// PROCESSOR: requires a fully-qualified processor class name")
                        processor.add(value)
                    }
                    "CONFIDENCE" -> {
                        confidence = ConfidenceLevel.entries.firstOrNull { it.name == value }
                            ?: fail(
                                i,
                                "invalid CONFIDENCE '$value'; expected one of ${ConfidenceLevel.entries.joinToString()}"
                            )
                    }
                    "LANGUAGE" -> {
                        if (value.isEmpty()) fail(i, "// LANGUAGE: requires a value")
                        languageVersion = value
                    }
                    "API_VERSION" -> {
                        if (value.isEmpty()) fail(i, "// API_VERSION: requires a value")
                        apiVersion = value
                    }
                    "JVM_TARGET" -> {
                        if (value.isEmpty()) fail(i, "// JVM_TARGET: requires a value")
                        jvmTarget = value
                    }
                    else -> fail(
                        i,
                        "unknown top directive // $key:; supported directives are " +
                            "PROCESSOR, CONFIDENCE, LANGUAGE, API_VERSION, JVM_TARGET"
                    )
                }
            }
            i++
        }
        if (expectationsBlockLineIndex < 0) {
            closeCurrentSource(text.length)
        }

        if (processor.isEmpty()) {
            fail(0, "missing required // PROCESSOR: directive")
        }
        if (sources.isEmpty()) {
            fail(0, "missing required $FILE_PREFIX section")
        }

        val definitions = LinkedHashMap<Long, MarkerDefinition>()
        if (expectationsBlockLineIndex >= 0) {
            val seenIds = HashSet<Long>()
            var currentId: Long? = null
            var currentType: String? = null
            var currentFields: MutableMap<String, Any?>? = null
            var pendingListKey: String? = null

            fun finishCurrent() {
                val id = currentId ?: return
                definitions[id] = MarkerDefinition(currentType!!, currentFields!!)
            }

            for (j in expectationsBlockLineIndex + 1 until lines.size) {
                val rawLine = lines[j].text
                if (rawLine.isBlank()) continue
                val trimmedStart = rawLine.trimStart()
                if (!trimmedStart.startsWith("//")) {
                    fail(j, "expectation definition must start with //: $rawLine")
                }
                val afterSlashes = trimmedStart.removePrefix("//")
                val body = if (afterSlashes.startsWith(" ")) afterSlashes.substring(1) else afterSlashes
                if (body.isBlank()) continue
                val indent = body.takeWhile { it == ' ' }.length
                val content = body.substring(indent).trimEnd()

                if (indent == 0) {
                    val colon = content.indexOf(':')
                    if (colon <= 0) {
                        fail(j, "expectation header must be '<id>: <IssueType>'")
                    }
                    val idText = content.substring(0, colon).trim()
                    val id = idText.toLongOrNull()
                        ?: fail(j, "expectation id must be a positive integer, got '$idText'")
                    if (id < 1) fail(j, "expectation id must be positive, got '$id'")
                    if (!seenIds.add(id)) {
                        fail(j, "duplicate expectation definition for id $id")
                    }
                    val typeName = content.substring(colon + 1).trim()
                    if (typeName.isEmpty()) fail(j, "expectation $id is missing an issue type")
                    if (typeName.any { it.isWhitespace() }) {
                        fail(j, "expectation $id issue type must not contain whitespace: '$typeName'")
                    }
                    finishCurrent()
                    currentId = id
                    currentType = typeName
                    currentFields = LinkedHashMap()
                    pendingListKey = null
                    continue
                }

                val id = currentId ?: fail(j, "expectation field appears before any '<id>: <IssueType>' header")
                val fields = currentFields!!
                if (content == "-" || content.startsWith("- ")) {
                    val listKey = pendingListKey
                        ?: fail(j, "list item without a preceding 'field:' line (expectation $id)")
                    val itemText = content.removePrefix("-").trim()
                    @Suppress("UNCHECKED_CAST")
                    val list = fields[listKey] as MutableList<Any?>
                    list.add(parseDefinitionValue(file, j + 1, itemText) { message -> fail(j, message) })
                    continue
                }
                val colon = content.indexOf(':')
                if (colon <= 0) {
                    fail(j, "expectation field must be '<field>: <value>'")
                }
                val key = content.substring(0, colon).trim()
                if (key.isEmpty() || key.any { it.isWhitespace() }) {
                    fail(j, "invalid expectation field name '$key'")
                }
                val valueText = content.substring(colon + 1).trim()
                if (valueText.isEmpty()) {
                    fields[key] = ArrayList<Any?>()
                    pendingListKey = key
                } else {
                    fields[key] = parseDefinitionValue(file, j + 1, valueText) { message -> fail(j, message) }
                    pendingListKey = null
                }
            }
            finishCurrent()
        }

        val anchors = LinkedHashMap<String, Int>()
        for (source in sources) {
            for ((label, line) in parseAnchors(file, source)) {
                val previous = anchors.put(label, line)
                if (previous != null) {
                    throw TestDataParseException(
                        "$file: duplicate EXPECT-ANCHOR '$label' in ${source.relativePath}:$line"
                    )
                }
            }
        }

        val expected = ArrayList<ExpectedIssue>()
        val usedIds = HashSet<Long>()
        for (source in sources) {
            expected.addAll(parseMarkers(file, source, definitions, usedIds, anchors))
        }
        val unusedIds = definitions.keys.filter { it !in usedIds }.sorted()
        if (unusedIds.isNotEmpty()) {
            throw TestDataParseException(
                "$file: expectation definition(s) never referenced by a marker: ${unusedIds.joinToString()}"
            )
        }
        val strippedSources = sources.map { source ->
            source.copy(content = stripMarkers(source.content))
        }

        return TestCaseData(
            file = file,
            directives = TestDataDirectives(
                processorFqcn = processor.single(),
                confidence = confidence ?: ConfidenceLevel.DEFAULT,
                languageVersion = languageVersion,
                apiVersion = apiVersion,
                jvmTarget = jvmTarget,
            ),
            sources = strippedSources,
            expected = expected,
            rawText = text,
            expectationsBlockOffset = expectationsBlockOffset,
        )
    }

    private fun parseDefinitionValue(
        file: Path,
        lineNumber: Int,
        raw: String,
        fail: (String) -> Nothing,
    ): Any? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            throw TestDataParseException("$file:$lineNumber: empty expectation value")
        }
        if (trimmed.startsWith("{") || trimmed.startsWith("[") || trimmed.startsWith("\"")) {
            val element = try {
                JsonParser.parseString(trimmed)
            } catch (e: Exception) {
                fail("invalid JSON value '$trimmed': ${e.message}")
            }
            return TestJson.fromJsonElement(element)
        }
        return when {
            trimmed == "true" -> true
            trimmed == "false" -> false
            trimmed == "null" -> null
            Regex("-?\\d+").matches(trimmed) -> trimmed.toLong()
            Regex("-?\\d+\\.\\d+([eE][+-]?\\d+)?").matches(trimmed) -> trimmed.toDouble()
            else -> trimmed
        }
    }

    private fun stripMarkers(content: String): String {
        val sb = StringBuilder()
        var start = 0
        while (start < content.length) {
            val newline = content.indexOf('\n', start)
            if (newline < 0) {
                sb.append(stripMarkersFromLine(content.substring(start)))
                break
            }
            var textEnd = newline
            var ending = "\n"
            if (textEnd > start && content[textEnd - 1] == '\r') {
                textEnd--
                ending = "\r\n"
            }
            sb.append(stripMarkersFromLine(content.substring(start, textEnd)))
            sb.append(ending)
            start = newline + 1
        }
        return sb.toString()
    }

    private fun stripMarkersFromLine(line: String): String {
        val match = STRIP_REGEX.find(line) ?: return line
        return line.substring(0, match.range.first).trimEnd()
    }

    private fun parseAnchors(file: Path, source: TestDataSourceFile): Map<String, Int> {
        val result = LinkedHashMap<String, Int>()
        val contentLines = source.content.split('\n').map { it.removeSuffix("\r") }
        for ((index, lineText) in contentLines.withIndex()) {
            for (match in ANCHOR_REGEX.findAll(lineText)) {
                val label = match.groupValues[1]
                val lineNumber = index + 1
                if (result.put(label, lineNumber) != null) {
                    throw TestDataParseException(
                        "$file: duplicate EXPECT-ANCHOR '$label' in ${source.relativePath}:$lineNumber"
                    )
                }
            }
        }
        return result
    }

    private fun resolveExpectedFields(
        file: Path,
        origin: String,
        fields: Map<String, Any?>,
        anchors: Map<String, Int>,
    ): Map<String, Any?> {
        fun resolve(value: Any?): Any? = when (value) {
            is String -> {
                if (value.startsWith("@")) {
                    val label = value.substring(1)
                    val line = anchors[label]
                        ?: throw TestDataParseException(
                            "$file: $origin references undefined EXPECT-ANCHOR '$label'"
                        )
                    line.toLong()
                } else {
                    value
                }
            }
            is Map<*, *> -> value.entries.associate { (k, v) -> k to resolve(v) }
            is List<*> -> value.map { resolve(it) }
            else -> value
        }
        return fields.mapValues { resolve(it.value) }
    }

    private fun parseMarkers(
        file: Path,
        source: TestDataSourceFile,
        definitions: Map<Long, MarkerDefinition>,
        usedIds: MutableSet<Long>,
        anchors: Map<String, Int>,
    ): List<ExpectedIssue> {
        val result = ArrayList<ExpectedIssue>()
        val contentLines = source.content.split('\n').map { it.removeSuffix("\r") }
        for ((index, lineText) in contentLines.withIndex()) {
            val matches = MARKER_REGEX.findAll(lineText).toList()
            if (matches.isEmpty()) continue
            matches.forEachIndexed { matchIndex, match ->
                val contentStart = match.range.last + 1
                val contentEnd = matches.getOrNull(matchIndex + 1)?.range?.first ?: lineText.length
                val markerContent = lineText.substring(contentStart, contentEnd).trim()
                val lineNumber = index + 1
                if (markerContent.isEmpty()) {
                    throw TestDataParseException(
                        "$file: empty EXPECT marker in ${source.relativePath}:$lineNumber"
                    )
                }
                val isFileMarker = match.groupValues[1] == "EXPECT-FILE"
                val idTokens = markerContent.split(Regex("[,\\s;]+")).filter { it.isNotEmpty() }
                for (idToken in idTokens) {
                    val id = idToken.toLongOrNull()
                        ?: throw TestDataParseException(
                            "$file: EXPECT marker in ${source.relativePath}:$lineNumber " +
                                "must reference an expectation id, got '$idToken'"
                        )
                    val definition = definitions[id]
                        ?: throw TestDataParseException(
                            "$file: EXPECT marker in ${source.relativePath}:$lineNumber " +
                                "references undefined expectation id $id"
                        )
                    if (!usedIds.add(id)) {
                        throw TestDataParseException(
                            "$file: expectation id $id is referenced by more than one marker " +
                                "(at ${source.relativePath}:$lineNumber)"
                        )
                    }
                    result.add(
                        ExpectedIssue(
                            file = source.relativePath,
                            line = if (isFileMarker) null else lineNumber,
                            typeName = definition.typeName,
                            fields = resolveExpectedFields(
                                file,
                                "${source.relativePath}:$lineNumber (id $id)",
                                definition.fields,
                                anchors,
                            ),
                            origin = "${source.relativePath}:$lineNumber (id $id)",
                        )
                    )
                }
            }
        }
        return result
    }

    private fun validatePath(file: Path, lineIndex: Int, path: String, seenPaths: MutableSet<String>) {
        fun fail(message: String): Nothing =
            throw TestDataParseException("$file:${lineIndex + 1}: $message")

        if (path.isEmpty()) {
            fail("$FILE_PREFIX requires a relative file path")
        }
        val normalizedSep = path.replace('\\', '/')
        if (normalizedSep.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(normalizedSep)) {
            fail("absolute path is not allowed in $FILE_PREFIX: $path")
        }
        val segments = normalizedSep.split('/')
        if (segments.any { it.isEmpty() }) {
            fail("invalid path in $FILE_PREFIX: $path")
        }
        if (segments.any { it == ".." }) {
            fail("path traversal ('..') is not allowed in $FILE_PREFIX: $path")
        }
        if (segments.any { it == "." }) {
            fail("'.' path segments are not allowed in $FILE_PREFIX: $path")
        }
        val normalized = segments.joinToString("/")
        if (!seenPaths.add(normalized)) {
            fail("duplicate $FILE_PREFIX path: $normalized")
        }
    }

    private fun splitLines(text: String): List<Line> {
        val lines = ArrayList<Line>()
        var start = 0
        while (start < text.length) {
            val newline = text.indexOf('\n', start)
            if (newline < 0) {
                lines.add(Line(text.substring(start), start))
                break
            }
            var end = newline
            if (end > start && text[end - 1] == '\r') end--
            lines.add(Line(text.substring(start, end), start))
            start = newline + 1
        }
        return lines
    }
}
