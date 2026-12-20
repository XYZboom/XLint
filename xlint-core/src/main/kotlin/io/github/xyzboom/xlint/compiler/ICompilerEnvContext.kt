package io.github.xyzboom.xlint.compiler

import com.intellij.psi.PsiJavaFile
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.psi.KtFile
import java.nio.file.Path

interface ICompilerEnvContext {
    fun runAnalyze(action: KaSession.() -> Unit)
    fun runKotlinAnalyze(action: KaSession.() -> Unit) = runAnalyze(action)
    fun runJavaAnalyze(action: KaSession.() -> Unit) = runAnalyze(action)
    val ktSourceFiles: Collection<KtFile>
    val javaSourceFiles: Collection<PsiJavaFile>

    /**
     * Classpath entries supplied by the front end (for example the CLI
     * `--class-path` option). Backends should consume these entries rather
     * than asking the user to specify input JARs a second time.
     */
    val classpath: Collection<Path>
}