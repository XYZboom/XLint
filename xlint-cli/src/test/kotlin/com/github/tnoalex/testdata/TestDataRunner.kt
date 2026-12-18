package com.github.tnoalex.testdata

import com.github.tnoalex.parser.CliCompilerEnvironmentContext
import com.github.tnoalex.specs.KotlinCompilerSpec
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.analysis.DefaultNullabilityQueryService
import io.github.xyzboom.xlint.analysis.NullabilityQueryClient
import io.github.xyzboom.xlint.config.loadConfig
import io.github.xyzboom.xlint.processor.IJavaProcessor
import io.github.xyzboom.xlint.processor.IKotlinProcessor
import io.github.xyzboom.xlint.processor.IProcessor
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.useSiteSession
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import java.util.TreeMap

object TestDataRunner {
    const val UPDATE_SYSTEM_PROPERTY = "xlint.update.test.data"

    private val STRIP_REGEX = Regex("//\\s*(?:EXPECT(?:-FILE)?|EXPECT-ANCHOR)\\s*:")
    private val MARKER_EXCLUDED_FIELDS = setOf(
        "startLine",
        "confidenceLevel",
        "layer",
        "valueParamList",
    )

    private val defaultKotlinStdLib: Path by lazy {
        File(CharRange::class.java.protectionDomain.codeSource.location.toURI()).toPath()
    }

    fun isUpdateMode(): Boolean =
        System.getProperty(UPDATE_SYSTEM_PROPERTY)?.equals("true", ignoreCase = true) == true

    fun runTestDataFile(file: Path) {
        val data = TestDataParser.parse(file)
        if (!isUpdateMode()) {
            validateExpectedStartColumns(data)
        }
        val actualIssues = try {
            execute(data)
        } catch (e: Throwable) {
            throw AssertionError("Error while running test data file $file: ${e.message}", e)
        }

        if (isUpdateMode()) {
            updateMarkers(data, actualIssues)
            return
        }

        val message = buildFailureMessage(data, data.expected, actualIssues)
        if (message != null) {
            throw AssertionError(message)
        }
    }

    private fun validateExpectedStartColumns(data: TestCaseData) {
        val missing = data.expected.filter { it.line != null && it.fields["startColumn"] !is Number }
        if (missing.isEmpty()) return
        val details = missing.joinToString("\n") {
            "  - ${it.origin}: ${it.typeName} at ${it.file}:${it.line}"
        }
        throw AssertionError(
            "Test data file: ${data.file}\n" +
                "Positioned expectations must declare a numeric startColumn:\n$details"
        )
    }

    private fun execute(data: TestCaseData): List<Map<String, Any?>> {
        val tempDir = Files.createTempDirectory("xlint-testdata-")
        try {
            for (source in data.sources) {
                val target = tempDir.resolve(source.relativePath).normalize()
                check(target.startsWith(tempDir)) {
                    "Source path escapes temp directory: ${source.relativePath}"
                }
                target.parent?.let { Files.createDirectories(it) }
                Files.writeString(target, source.content, StandardCharsets.UTF_8)
            }

            val compilerSpec = KotlinCompilerSpec(
                srcPath = tempDir,
                classpath = listOf(tempDir),
                jdkHome = Path.of(System.getProperty("java.home")),
                apiVersion = data.directives.apiVersion ?: "2.3",
                languageVersion = data.directives.languageVersion ?: "2.3",
                jvmTarget = data.directives.jvmTarget ?: "1.8",
                kotlinStdLibPath = defaultKotlinStdLib,
                disableCompilerLog = true,
            )

            CliCompilerEnvironmentContext(compilerSpec).use { env ->
                return analyze(env.module) {
                    val session = useSiteSession
                    val context = XLintContext(
                        session = session,
                        confidenceLevel = data.directives.confidence,
                        nullabilityBackend = NullabilityQueryClient(DefaultNullabilityQueryService()),
                    )
                    val processor = createProcessor(data)
                    processor.configure(loadConfig())

                    with(context) {
                        processor.onBeforeProcess()
                        for (ktFile in env.ktSourceFiles) {
                            (processor as? IKotlinProcessor)?.process(ktFile)
                        }
                        for (javaFile in env.javaSourceFiles) {
                            (processor as? IJavaProcessor)?.process(javaFile)
                        }
                        processor.onAfterProcess()
                    }

                    context.issues.map { IssueTestSerializer.serialize(it, tempDir) }
                }
            }
        } finally {
            cleanup(tempDir)
        }
    }

    private fun createProcessor(data: TestCaseData): IProcessor {
        val fqcn = data.directives.processorFqcn
        val instance = try {
            Class.forName(fqcn).getDeclaredConstructor().newInstance()
        } catch (e: Throwable) {
            throw AssertionError(
                "Cannot instantiate processor '$fqcn' for test data file ${data.file}",
                e
            )
        }
        return instance as? IProcessor
            ?: throw AssertionError(
                "Processor '$fqcn' does not implement IProcessor (test data file ${data.file})"
            )
    }

    private data class EditableLine(var text: String, val ending: String)
    private data class IssuePlan(
        val issueMap: Map<String, Any?>,
        val hostFile: String,
        val startLine: Int?,
    )

    private fun splitLinesWithEndings(content: String): MutableList<EditableLine> {
        val result = ArrayList<EditableLine>()
        var start = 0
        while (start < content.length) {
            val newline = content.indexOf('\n', start)
            if (newline < 0) {
                result.add(EditableLine(content.substring(start), ""))
                break
            }
            var textEnd = newline
            var ending = "\n"
            if (textEnd > start && content[textEnd - 1] == '\r') {
                textEnd--
                ending = "\r\n"
            }
            result.add(EditableLine(content.substring(start, textEnd), ending))
            start = newline + 1
        }
        return result
    }

    private fun updateMarkers(data: TestCaseData, actual: List<Map<String, Any?>>) {
        val linesByPath = LinkedHashMap<String, MutableList<EditableLine>>()
        for (source in data.sources) {
            val lines = splitLinesWithEndings(source.content)
            for (line in lines) {
                val match = STRIP_REGEX.find(line.text)
                if (match != null) {
                    line.text = line.text.substring(0, match.range.first).trimEnd()
                }
            }
            linesByPath[source.relativePath] = lines
        }

        val plans = actual.map { issueMap ->
            @Suppress("UNCHECKED_CAST")
            val fields = issueMap["fields"] as Map<String, Any?>
            IssuePlan(
                issueMap = issueMap,
                hostFile = chooseHostFile(fields, linesByPath),
                startLine = (fields["startLine"] as? Number)?.toInt(),
            )
        }.sortedWith(
            compareBy<IssuePlan>(
                { it.hostFile },
                { it.startLine ?: Int.MAX_VALUE },
                { it.issueMap["type"] as? String ?: "" },
                { TestJson.canonicalJson(it.issueMap) },
            )
        )

        val definitionLines = ArrayList<String>()
        val pendingMarkers = LinkedHashMap<Pair<String, Int>, MutableList<String>>()
        for ((index, plan) in plans.withIndex()) {
            val id = (index + 1).toString()
            val lines = linesByPath[plan.hostFile]
                ?: throw IllegalStateException(
                    "Cannot find host file '${plan.hostFile}' in test data file ${data.file}"
                )
            if (plan.startLine != null) {
                if (plan.startLine !in 1..lines.size) {
                    throw IllegalStateException(
                        "Issue startLine ${plan.startLine} is outside '${plan.hostFile}' " +
                            "(${lines.size} lines) for test data file ${data.file}"
                    )
                }
                pendingMarkers.getOrPut(plan.hostFile to (plan.startLine - 1)) { ArrayList() }.add(id)
            } else {
                if (lines.isEmpty()) lines.add(EditableLine("", ""))
                val lineIndex = lines.indexOfFirst { it.text.isNotBlank() }.takeIf { it >= 0 } ?: 0
                appendMarker(lines[lineIndex], "EXPECT-FILE", id)
            }
            @Suppress("UNCHECKED_CAST")
            val planFields = plan.issueMap["fields"] as Map<String, Any?>
            val secondaryFile = planFields["calledFunctionFile"] as? String
            val secondaryLine = (planFields["calledFunctionStartLine"] as? Number)?.toInt()
            if (secondaryFile != null && secondaryLine != null) {
                val secondaryLines = linesByPath[secondaryFile]
                    ?: throw IllegalStateException(
                        "Cannot find secondary anchor file '$secondaryFile' in test data file ${data.file}"
                    )
                if (secondaryLine !in 1..secondaryLines.size) {
                    throw IllegalStateException(
                        "Issue calledFunctionStartLine $secondaryLine is outside '$secondaryFile' " +
                            "(${secondaryLines.size} lines) for test data file ${data.file}"
                    )
                }
                appendAnchor(secondaryLines[secondaryLine - 1], "callee_$id")
            }
            definitionLines.addAll(buildDefinitionLines(id, plan.issueMap))
        }
        for ((key, ids) in pendingMarkers) {
            val (hostFile, lineIndex) = key
            appendMarker(linesByPath.getValue(hostFile)[lineIndex], "EXPECT", ids.joinToString(", "))
        }

        val updatedContents = LinkedHashMap<String, String>()
        for (source in data.sources) {
            val lines = linesByPath.getValue(source.relativePath)
            updatedContents[source.relativePath] = buildString {
                for (line in lines) {
                    append(line.text)
                    append(line.ending)
                }
            }
        }

        val baseText = data.expectationsBlockOffset?.let { data.rawText.substring(0, it) } ?: data.rawText
        val sb = StringBuilder()
        var cursor = 0
        for (source in data.sources.sortedBy { it.startOffset }) {
            sb.append(baseText, cursor, source.startOffset)
            sb.append(updatedContents.getValue(source.relativePath))
            cursor = source.endOffset
        }
        sb.append(baseText, cursor, baseText.length)

        val newline = if (data.rawText.contains("\r\n")) "\r\n" else "\n"
        val hadTrailingNewline = data.rawText.endsWith("\n")
        if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append(newline)
        sb.append("// EXPECTATIONS:")
        if (definitionLines.isNotEmpty()) {
            sb.append(newline)
            sb.append(definitionLines.joinToString(newline))
            if (hadTrailingNewline) sb.append(newline)
        } else if (hadTrailingNewline) {
            sb.append(newline)
        }
        Files.writeString(data.file, sb.toString(), StandardCharsets.UTF_8)
    }

    private fun appendMarker(line: EditableLine, kind: String, spec: String) {
        val trimmed = line.text.trimEnd()
        line.text = if (trimmed.isEmpty()) "// $kind: $spec" else "$trimmed // $kind: $spec"
    }

    private fun appendAnchor(line: EditableLine, label: String) {
        val trimmed = line.text.trimEnd()
        line.text = if (trimmed.isEmpty()) {
            "// EXPECT-ANCHOR: $label"
        } else {
            "$trimmed // EXPECT-ANCHOR: $label"
        }
    }

    private fun buildDefinitionLines(id: String, issueMap: Map<String, Any?>): List<String> {
        val typeName = (issueMap["type"] as? String)?.substringAfterLast('.')
            ?: throw IllegalStateException("Serialized issue has no type: $issueMap")
        @Suppress("UNCHECKED_CAST")
        val fields = issueMap["fields"] as Map<String, Any?>
        val selected = TreeMap<String, Any?>()
        for ((key, value) in fields) {
            if (key in MARKER_EXCLUDED_FIELDS) continue
            if (value == null) continue
            if (key == "content") {
                if (value !is String || value.contains('\n') || value.length > 100) continue
            }
            selected[key] = value
        }
        val lines = ArrayList<String>()
        lines.add("// $id: $typeName")
        for ((key, value) in selected) {
            if (key == "calledFunctionStartLine") {
                lines.add("//   $key: @callee_$id")
                continue
            }
            val canonical = TestJson.canonicalize(value)
            if (canonical is List<*>) {
                if (canonical.isEmpty()) {
                    lines.add("//   $key: []")
                } else if (canonical.all { it !is List<*> && it !is Map<*, *> }) {
                    lines.add("//   $key:")
                    for (item in canonical) {
                        lines.add("//     - ${formatMarkerValue(item)}")
                    }
                } else {
                    lines.add("//   $key: ${TestJson.toJson(canonical)}")
                }
            } else {
                lines.add("//   $key: ${formatMarkerValue(canonical)}")
            }
        }
        return lines
    }

    private fun formatMarkerValue(value: Any?): String {
        val canonical = TestJson.canonicalize(value)
        if (canonical is String) {
            val needsQuote = canonical.isEmpty() ||
                canonical != canonical.trim() ||
                canonical.contains('\n') ||
                canonical.contains('\r') ||
                canonical.contains('"') ||
                canonical.contains('\\') ||
                canonical.startsWith("[") ||
                canonical.startsWith("{") ||
                canonical in setOf("true", "false", "null") ||
                Regex("-?\\d+(\\.\\d+)?").matches(canonical)
            return if (needsQuote) TestJson.toJson(canonical) else canonical
        }
        return TestJson.toJson(canonical)
    }

    private fun chooseHostFile(
        fields: Map<String, Any?>,
        linesByPath: Map<String, MutableList<EditableLine>>,
    ): String {
        val affectedFiles = (fields["affectedFiles"] as? List<*>)?.filterIsInstance<String>().orEmpty()
        if (affectedFiles.isEmpty()) {
            throw IllegalStateException("Serialized issue has no affectedFiles: $fields")
        }
        if (affectedFiles.size == 1) return affectedFiles.single()

        val startLine = (fields["startLine"] as? Number)?.toInt()
        val content = fields["content"] as? String
        if (startLine != null && content != null && !content.contains('\n')) {
            val snippet = content.trim()
            for (file in affectedFiles) {
                val lineText = linesByPath[file]?.getOrNull(startLine - 1)?.text ?: continue
                if (lineText.contains(snippet)) return file
            }
        }
        return affectedFiles.firstOrNull { it.endsWith(".java") } ?: affectedFiles.first()
    }

    private fun buildFailureMessage(
        data: TestCaseData,
        expected: List<ExpectedIssue>,
        actual: List<Map<String, Any?>>,
    ): String? {
        val remainingActual = actual.toMutableList()
        val missing = ArrayList<ExpectedIssue>()
        val mismatches = ArrayList<String>()

        for (exp in expected) {
            val index = remainingActual.indexOfFirst { matches(exp, it) }
            if (index >= 0) {
                remainingActual.removeAt(index)
            } else {
                val candidateIndex = remainingActual.indexOfFirst {
                    typeMatches(exp.typeName, it["type"] as? String)
                }
                if (candidateIndex >= 0) {
                    val candidate = remainingActual.removeAt(candidateIndex)
                    mismatches.add(formatMismatch(exp, candidate))
                } else {
                    missing.add(exp)
                }
            }
        }
        val unexpected = remainingActual

        if (missing.isEmpty() && mismatches.isEmpty() && unexpected.isEmpty()) {
            return null
        }

        val sb = StringBuilder()
        sb.appendLine("Test data file: ${data.file}")
        sb.appendLine("Expected issues (markers): ${expected.size}, actual issues: ${actual.size}")

        if (missing.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("Missing issues (marker matched no actual issue): ${missing.size}")
            missing.forEach {
                sb.appendLine("  ${it.origin}: ${it.typeName} ${formatExpectedFields(it)}".trimEnd())
            }
        }
        if (mismatches.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("Mismatched issues:")
            mismatches.forEach { sb.appendLine(it) }
        }
        if (unexpected.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("Unexpected issues (reported but not expected): ${unexpected.size}")
            unexpected.forEach { sb.appendLine("  " + IssueTestSerializer.toGoldenJson(it)) }
        }
        return sb.toString().trimEnd()
    }

    private fun typeMatches(expectedType: String, actualType: String?): Boolean {
        if (actualType == null) return false
        return if (expectedType.contains('.')) {
            actualType == expectedType
        } else {
            actualType == expectedType || actualType.substringAfterLast('.') == expectedType
        }
    }

    private fun matches(expected: ExpectedIssue, actual: Map<String, Any?>): Boolean {
        val actualType = actual["type"] as? String ?: return false
        if (!typeMatches(expected.typeName, actualType)) return false
        @Suppress("UNCHECKED_CAST")
        val fields = actual["fields"] as? Map<String, Any?> ?: return false
        val affectedFiles = (fields["affectedFiles"] as? List<*>)?.filterIsInstance<String>().orEmpty()
        if (expected.file !in affectedFiles) return false
        if (expected.line != null) {
            val actualLine = (fields["startLine"] as? Number)?.toInt()
            if (actualLine != expected.line) return false
        }
        for ((key, expectedValue) in expected.fields) {
            if (!fields.containsKey(key)) return false
            if (TestJson.canonicalJson(fields[key]) != TestJson.canonicalJson(expectedValue)) return false
        }
        return true
    }

    private fun formatExpectedFields(expected: ExpectedIssue): String {
        return expected.fields.entries.joinToString(" ") { (key, value) ->
            "$key=${TestJson.canonicalJson(value)}"
        }
    }

    private fun formatMismatch(expected: ExpectedIssue, actual: Map<String, Any?>): String {
        val sb = StringBuilder()
        sb.appendLine(
            "- marker ${expected.origin}: ${expected.typeName} ${formatExpectedFields(expected)}".trimEnd()
        )
        @Suppress("UNCHECKED_CAST")
        val fields = actual["fields"] as? Map<String, Any?> ?: emptyMap()
        val affectedFiles = (fields["affectedFiles"] as? List<*>)?.filterIsInstance<String>().orEmpty()
        if (expected.file !in affectedFiles) {
            sb.appendLine("  affectedFiles: expected to contain '${expected.file}', actual=$affectedFiles")
        }
        if (expected.line != null) {
            val actualLine = (fields["startLine"] as? Number)?.toInt()
            if (actualLine != expected.line) {
                sb.appendLine("  startLine: expected=${expected.line}, actual=${actualLine ?: "<absent>"}")
            }
        }
        for ((key, expectedValue) in expected.fields.toSortedMap()) {
            if (!fields.containsKey(key)) {
                sb.appendLine("  field '$key': expected=${TestJson.canonicalJson(expectedValue)}, actual=<absent>")
            } else if (TestJson.canonicalJson(fields[key]) != TestJson.canonicalJson(expectedValue)) {
                sb.appendLine(
                    "  field '$key': expected=${TestJson.canonicalJson(expectedValue)}, " +
                        "actual=${TestJson.canonicalJson(fields[key])}"
                )
            }
        }
        sb.appendLine("  actual: ${IssueTestSerializer.toGoldenJson(actual)}")
        return sb.toString().trimEnd()
    }

    private fun cleanup(dir: Path) {
        try {
            Files.walk(dir).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        } catch (e: Exception) {
            System.err.println("Failed to clean up temp testData directory $dir: ${e.message}")
        }
    }
}
