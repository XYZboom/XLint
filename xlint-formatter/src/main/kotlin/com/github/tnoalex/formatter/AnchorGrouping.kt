package com.github.tnoalex.formatter

import com.github.tnoalex.issues.Issue
import com.github.tnoalex.specs.FormatterSpec

/**
 * Groups diagnostics by their coarse declaration-level [Issue.anchor] while
 * preserving every issue occurrence and its detail fields.
 */
object AnchorGrouping {
    fun group(issues: Collection<Issue>, spec: FormatterSpec): List<Map<String, Any>> {
        return issues
            .filter { it.anchor != null }
            .groupBy { it.anchor!!.stableKey }
            .toSortedMap()
            .map { (_, groupedIssues) ->
                val anchor = groupedIssues.first().anchor!!
                val details = groupedIssues
                    .map { it.unwrap(spec) }
                    .sortedWith(
                        compareBy<Map<String, Any>>(
                            { it["issueName"] as? String ?: "" },
                            { (it["affectedFiles"] as? List<*>)?.firstOrNull() as? String ?: "" },
                            { (it["startLine"] as? Number)?.toInt() ?: 0 },
                            { (it["startColumn"] as? Number)?.toInt() ?: 0 },
                            { it["anchorRole"] as? String ?: "" },
                            { (it["parameterIndex"] as? Number)?.toInt() ?: -1 },
                            { it["content"] as? String ?: "" },
                        )
                    )
                LinkedHashMap<String, Any>().apply {
                    put("anchor", anchor.toReportMap())
                    put("issueCount", details.size)
                    put("issues", details)
                }
            }
    }
}
