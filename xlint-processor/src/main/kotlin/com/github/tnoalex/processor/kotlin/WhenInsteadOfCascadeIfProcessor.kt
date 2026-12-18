package com.github.tnoalex.processor.kotlin

import com.github.tnoalex.processor.utils.startPosition
import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.kotlin.WhenInsteadOfCascadeIfIssue
import com.github.tnoalex.processor.utils.filePath
import com.intellij.lang.Language
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.annotations.Processor
import io.github.xyzboom.xlint.config.ConfigProvider
import io.github.xyzboom.xlint.processor.IKotlinProcessor
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid

@Processor
class WhenInsteadOfCascadeIfProcessor : IKotlinProcessor {
    override val severity: Severity
        get() = Severity.CODE_SMELL
    override val supportLanguage: List<Language>
        get() = listOf(KotlinLanguage.INSTANCE)

    private var maxCascadeIfDepth = 3

    override fun configure(config: ConfigProvider) {
        this.maxCascadeIfDepth = config.getInt("expression.ifCascadeDepth", 3)
    }

    context(context: XLintContext)
    override fun process(file: KtFile) {
        file.accept(object : KtTreeVisitorVoid() {
            override fun visitIfExpression(expression: KtIfExpression) {
                // if ... else if ..
                if (expression.parent.node.elementType == KtNodeTypes.ELSE) return super.visitIfExpression(expression)
                val cascadeDepth = maxCascadeDepth(expression) + 1
                if (cascadeDepth >= maxCascadeIfDepth) {
                    context.reportIssue(
                        WhenInsteadOfCascadeIfIssue(
                            expression.filePath,
                            expression.text,
                            cascadeDepth,
                            expression.startPosition
                        )
                    )
                }
                super.visitIfExpression(expression)
            }
        })
    }

    private fun maxCascadeDepth(expression: KtExpression?, depth: Int = 0): Int {
        if (expression == null || expression !is KtIfExpression) return depth
        return maxCascadeDepth(expression.`else`, depth + 1)
    }
}