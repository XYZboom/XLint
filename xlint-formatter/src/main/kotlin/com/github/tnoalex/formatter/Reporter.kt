package com.github.tnoalex.formatter

import com.github.tnoalex.XLintCoreBundle
import com.github.tnoalex.specs.FormatterSpec
import io.github.xyzboom.xlint.IContext
import org.slf4j.LoggerFactory
import java.time.ZonedDateTime

class Reporter(private val formatterSpec: FormatterSpec, private val context: IContext) {

    private val currentFormatter = getFormatter(formatterSpec.resultFormat)

    fun report() {
        val summary = summary()
        val formatted = format(summary)
        currentFormatter.write(formatted, formatterSpec)
        logger.info("All done")
    }

    private fun format(report: Any): String {
        logger.info("Formatting")
        return currentFormatter.format(report)
    }

    private fun summary(): HashMap<String, out Any> {
        logger.info("Build summary")
        val summary = LinkedHashMap<String, Any>()
        summary["MetaInfo"] = getMetaInfo()
        val statistics = LinkedHashMap<String, HashMap<String, out Any>>()
        context.stats.forEach {
            statistics[it::class.simpleName.toString()] = it.unwrap(formatterSpec)
        }
        val issues = LinkedHashMap<String, ArrayList<Map<out Any, Any>>>()
        context.issues.forEach {
            issues.getOrPut(it.issueName) { ArrayList() }.add(it.unwrap(formatterSpec))
        }
        val issueStatistics = HashMap<String, Int>()
        issues.forEach { (k, v) ->
            issueStatistics[k] = v.size
        }
        statistics["IssueStatistics"] = issueStatistics
        val anchorCount = context.issues.count { it.anchor != null }
        statistics["AnchorStatistics"] = hashMapOf(
            "AnchorCount" to context.issues.mapNotNull { it.anchor?.stableKey }.distinct().size,
            "AnchoredIssueCount" to anchorCount,
            "UnanchoredIssueCount" to context.issues.size - anchorCount,
        )
        summary["Statistics"] = statistics
        summary["Issues"] = issues
        summary["AnchorGroups"] = AnchorGrouping.group(context.issues, formatterSpec)
        return summary
    }

    private fun getMetaInfo(): LinkedHashMap<String, Any> {
        val metaInfo = LinkedHashMap<String, Any>()
        metaInfo["XLintVersion"] = XLintCoreBundle.message("meta.XLintVersion")
        metaInfo["XLintBuildTime"] = XLintCoreBundle.message("meta.XLintBuildTime")
        metaInfo["Report Time"] = ZonedDateTime.now().toString()
        metaInfo["Source Base Path"] = formatterSpec.srcPathPrefix
        return metaInfo
    }

    companion object {
        fun getFormatter(type: FormatterTypeEnum): IFormatter {
            return when (type) {
                FormatterTypeEnum.JSON -> JsonFormatter()
                FormatterTypeEnum.XML -> XmlFormatter()
                FormatterTypeEnum.HTML -> HtmlFormatter()
                FormatterTypeEnum.TEXT -> TextFormatter()
            }
        }

        @JvmStatic
        private val logger = LoggerFactory.getLogger(Reporter::class.java)
    }
}
