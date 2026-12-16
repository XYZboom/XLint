package com.github.tnoalex.processor.common

import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.common.CircularReferencesIssue
import com.github.tnoalex.processor.utils.refCanNotResolveWarn
import com.github.tnoalex.processor.utils.referenceExpressionSelfOrInChildren
import com.intellij.psi.*
import com.intellij.psi.util.PsiTreeUtil
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.annotations.Processor
import io.github.xyzboom.xlint.processor.IJavaProcessor
import io.github.xyzboom.xlint.processor.IKotlinProcessor
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.javaInterop.KaElementJavaView
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.isInImportDirective
import org.jgrapht.Graph
import org.jgrapht.alg.connectivity.GabowStrongConnectivityInspector
import org.jgrapht.graph.DefaultEdge
import org.jgrapht.graph.builder.GraphTypeBuilder
import org.slf4j.LoggerFactory

@Processor
class CircularReferencesProcessor : IJavaProcessor, IKotlinProcessor {
    companion object {
        private val logger = LoggerFactory.getLogger(CircularReferencesProcessor::class.java)
    }

    override val severity: Severity = Severity.CODE_SMELL

    private var dependencyGraph = newEmptyGraph()

    context(context: XLintContext)
    override fun onAfterProcess() {
        val sccAlg = GabowStrongConnectivityInspector(dependencyGraph)
        val scc = sccAlg.stronglyConnectedComponents.filter { it.vertexSet().size > 1 } // Outliers also is scc
        scc.forEach {
            val subGraph = newEmptyGraph()
            it.vertexSet().forEach { v -> subGraph.addVertex(v) }
            it.edgeSet().forEach { e -> subGraph.addEdge(it.getEdgeSource(e), it.getEdgeTarget(e)) }
            context.reportIssue(CircularReferencesIssue(it.vertexSet().toHashSet(), subGraph))
        }
        dependencyGraph = newEmptyGraph()
    }

    private fun newEmptyGraph(): Graph<String, DefaultEdge> {
        return GraphTypeBuilder.directed<String, DefaultEdge>().allowingMultipleEdges(false)
            .allowingSelfLoops(false).edgeClass(DefaultEdge::class.java).weighted(false).buildGraph()
    }

    @OptIn(KaExperimentalApi::class)
    fun resolveRef(providerElement: PsiElement, consumeFile: String) {
        if (providerElement is PsiCompiledElement) return
        val srcElement =
            (providerElement as? KaElementJavaView)?.kotlinOrigin ?: providerElement
        val containingFile = srcElement.containingFile
        if (containingFile is PsiCompiledFile) return
        if (containingFile is KtFile && containingFile.virtualFile?.isInLocalFileSystem != true) return
        if (containingFile is PsiJavaFile) {
            val path = containingFile.virtualFile?.path ?: return
            addDependency(path, consumeFile)
            return
        }
        if (containingFile is KtFile) {
            val path = containingFile.virtualFile?.path ?: return
            addDependency(path, consumeFile)
        }
    }

    private fun addDependency(providerFile: String, consumeFile: String) {
        if (providerFile == consumeFile) return
        dependencyGraph.addVertex(providerFile)
        dependencyGraph.addEdge(providerFile, consumeFile)
    }

    context(context: XLintContext)
    override fun process(file: PsiJavaFile) {
        val fileName = file.virtualFile.path
        dependencyGraph.addVertex(fileName)
        file.accept(object : JavaRecursiveElementVisitor() {
            override fun visitReferenceElement(reference: PsiJavaCodeReferenceElement) {
                if (PsiTreeUtil.getParentOfType(reference, PsiPackageStatement::class.java) != null)
                    return super.visitReferenceElement(reference)
                if (PsiTreeUtil.getParentOfType(reference, PsiImportStatement::class.java) != null)
                    return super.visitReferenceElement(reference)
                try {
                    reference.resolve()?.let {
                        resolveRef(it, fileName)
                    }
                } catch (_: RuntimeException) {
                    logger.refCanNotResolveWarn(reference)
                }
                super.visitReferenceElement(reference)
            }
        })
    }

    context(context: XLintContext)
    override fun process(file: KtFile) {
        val fileName = file.virtualFilePath
        dependencyGraph.addVertex(fileName)
        file.accept(object : KtTreeVisitorVoid() {
            override fun visitReferenceExpression(expression: KtReferenceExpression) {
                if (expression.isInImportDirective()) return super.visitReferenceExpression(expression)
                if (PsiTreeUtil.getParentOfType(expression, KtPackageDirective::class.java) != null)
                    return super.visitReferenceExpression(expression)
                expression.referenceExpressionSelfOrInChildren().forEach {
                    try {
                        it.references.forEach { ref ->
                            ref.resolve()?.let { r -> resolveRef(r, fileName) }
                        }
                    } catch (_: RuntimeException) {
                        logger.refCanNotResolveWarn(expression)
                    }
                }
                super.visitReferenceExpression(expression)
            }
        })
    }
}
