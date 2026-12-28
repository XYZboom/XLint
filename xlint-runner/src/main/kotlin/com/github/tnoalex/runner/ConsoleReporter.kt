package com.github.tnoalex.runner

import com.github.tnoalex.issues.Issue
import com.github.tnoalex.issues.unpackingIssue
import io.github.xyzboom.xlint.XLintContext
import java.io.PrintStream
import java.nio.file.Path

/**
 * Prints compact, one-line diagnostics for build-tool consoles.
 *
 * Format: `<severity>: <absolute file>[:<line>] <issue name> [<content>]`
 */
internal object ConsoleReporter {
    private const val MAX_CONTENT_LENGTH = 80
    private val whitespace = Regex("\\s+")

    fun report(context: XLintContext, out: PrintStream) {
        context.issues
            .mapNotNull { it.toConsoleLine() }
            .sorted()
            .forEach(out::println)
        if (context.suppressedUnresolvedTypes > 0) out.println(context.unresolvedSummary)
    }

    private fun Issue.toConsoleLine(): String? {
        val files = affectedFiles
            .map { Path.of(it).toAbsolutePath().normalize().toString() }
            .sorted()
        val firstFile = files.firstOrNull() ?: return null
        val line = (unpackingIssue()["startLine"] as? Number)?.toInt()?.takeIf { it > 0 }
        val location = if (line != null) "$firstFile:$line" else firstFile
        val extraFiles = if (files.size > 1) " (+${files.size - 1} files)" else ""
        val detail = content
            ?.replace(whitespace, " ")
            ?.trim()
            ?.take(MAX_CONTENT_LENGTH)
            ?.takeIf { it.isNotEmpty() }
        val detailSuffix = if (detail != null) " [$detail]" else ""
        return "${severity.describe}: $location $issueName$extraFiles$detailSuffix"
    }
}
