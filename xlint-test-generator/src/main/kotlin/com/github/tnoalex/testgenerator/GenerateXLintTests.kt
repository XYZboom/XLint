package com.github.tnoalex.testgenerator

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Generates a single JUnit 5 test class whose nested classes mirror the testData directory
 * hierarchy, with one `@Test` method per testData project file.
 *
 * Usage: `GenerateXLintTests [generationRoot] [testDataRoot]`
 */
fun main(args: Array<String>) {
    if (args.isEmpty()) {
        System.err.println("Usage: GenerateXLintTests <generationRoot> [testDataRoot]")
        exitProcess(1)
    }
    val generationRoot = Path.of(args[0]).toAbsolutePath().normalize()
    val testDataRoot = Path.of(args.getOrElse(1) { "xlint-cli/src/test/testData" })
        .toAbsolutePath()
        .normalize()
    generateTests(testDataRoot, generationRoot)
}

private const val GENERATED_CLASS_NAME = "XLintTestDataGeneratedTest"
private const val GENERATED_PACKAGE = "com.github.tnoalex.testdata.generated"

private class DirectoryNode(val path: String) {
    val children = LinkedHashMap<String, DirectoryNode>()
    val files = ArrayList<String>()
}

fun generateTests(testDataRoot: Path, generationRoot: Path) {
    if (!Files.isDirectory(testDataRoot)) {
        error("testData directory does not exist: $testDataRoot")
    }
    val generatedPackageDir = generationRoot.resolve(GENERATED_PACKAGE.replace('.', '/'))
    Files.createDirectories(generatedPackageDir)

    fun escapeKotlinString(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    fun toPascalCase(value: String): String {
        val parts = value.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
        val joined = parts.joinToString("") { it.replaceFirstChar { c -> c.uppercaseChar() } }
        return when {
            joined.isEmpty() -> "Test"
            joined[0].isDigit() -> "_$joined"
            else -> joined
        }
    }

    val relativeFiles = Files.walk(testDataRoot).use { stream ->
        stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".kt") }
            .map { testDataRoot.relativize(it).toString().replace('\\', '/') }
            .sorted()
            .toList()
    }
    if (relativeFiles.isEmpty()) {
        error("No .kt test data files found under $testDataRoot")
    }

    val rootNode = DirectoryNode("")
    for (relativeFile in relativeFiles) {
        val segments = relativeFile.split('/')
        var node = rootNode
        for (segment in segments.dropLast(1)) {
            node = node.children.getOrPut(segment) {
                val path = if (node.path.isEmpty()) segment else "${node.path}/$segment"
                DirectoryNode(path)
            }
        }
        node.files.add(relativeFile)
    }

    val indentUnit = "    "

    fun emitClass(
        sb: StringBuilder,
        node: DirectoryNode,
        className: String,
        depth: Int,
        isRoot: Boolean,
    ) {
        val pad = indentUnit.repeat(depth)
        val memberPad = pad + indentUnit
        if (isRoot) {
            sb.appendLine("@TestMetadata(\"src/test/testData\")")
            sb.appendLine("@TestDataPath(\"\\\$PROJECT_ROOT\")")
            sb.appendLine("@Execution(ExecutionMode.SAME_THREAD)")
            sb.appendLine("class $className : XLintTestDataTest() {")
        } else {
            sb.appendLine("$pad@Nested")
            sb.appendLine("$pad@TestMetadata(\"${escapeKotlinString(node.path)}\")")
            sb.appendLine("$pad@Execution(ExecutionMode.SAME_THREAD)")
            sb.appendLine("${pad}inner class $className {")
        }

        val runCallPrefix = if (isRoot) "" else "this@$GENERATED_CLASS_NAME."
        val usedMethodNames = HashSet<String>()
        for (relativeFile in node.files.sorted()) {
            val fileName = relativeFile.substringAfterLast('/')
            val baseMethodName = "test" + toPascalCase(fileName.removeSuffix(".kt"))
            var methodName = baseMethodName
            var methodSuffix = 2
            while (!usedMethodNames.add(methodName)) {
                methodName = "${baseMethodName}_${methodSuffix++}"
            }
            sb.appendLine("$memberPad@Test")
            sb.appendLine("$memberPad@TestMetadata(\"${escapeKotlinString(relativeFile)}\")")
            sb.appendLine("${memberPad}fun $methodName() {")
            sb.appendLine("$memberPad    ${runCallPrefix}runTestDataFile(\"${escapeKotlinString(relativeFile)}\")")
            sb.appendLine("$memberPad}")
            sb.appendLine()
        }

        val usedChildClassNames = HashSet<String>()
        for ((segment, child) in node.children.toSortedMap()) {
            val baseChildClassName = toPascalCase(segment)
            var childClassName = baseChildClassName
            var childSuffix = 2
            while (!usedChildClassNames.add(childClassName)) {
                childClassName = "${baseChildClassName}_${childSuffix++}"
            }
            emitClass(sb, child, childClassName, depth + 1, isRoot = false)
            sb.appendLine()
        }
        sb.appendLine("$pad}")
    }

    val sb = StringBuilder()
    sb.appendLine("package $GENERATED_PACKAGE")
    sb.appendLine()
    sb.appendLine("import com.github.tnoalex.testdata.TestDataPath")
    sb.appendLine("import com.github.tnoalex.testdata.TestMetadata")
    sb.appendLine("import com.github.tnoalex.testdata.XLintTestDataTest")
    sb.appendLine("import org.junit.jupiter.api.Nested")
    sb.appendLine("import org.junit.jupiter.api.Test")
    sb.appendLine("import org.junit.jupiter.api.parallel.Execution")
    sb.appendLine("import org.junit.jupiter.api.parallel.ExecutionMode")
    sb.appendLine()
    sb.appendLine("/** This class is generated by :xlint-cli:generateTests. DO NOT MODIFY MANUALLY. */")
    emitClass(sb, rootNode, GENERATED_CLASS_NAME, 0, isRoot = true)

    val generatedFileName = "$GENERATED_CLASS_NAME.kt"
    Files.list(generatedPackageDir).use { entries ->
        entries.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".kt") }
            .filter { it.fileName.toString() != generatedFileName }
            .forEach { Files.delete(it) }
    }
    Files.writeString(
        generatedPackageDir.resolve(generatedFileName),
        sb.toString(),
        StandardCharsets.UTF_8
    )
}
