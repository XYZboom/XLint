package com.github.tnoalex.processor.utils

import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiCompiledFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiJavaFile
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.psiUtil.endOffset
import org.jetbrains.kotlin.psi.psiUtil.startOffset

/**
 * Returns the 1-based start line of this PSI element in its source file.
 *
 * Unlike [startLine], this property is safe to use for elements that may come
 * from a compiled library (for example `calleeTarget.psi` for a Java method
 * loaded from a JAR). Compiled elements are backed by a class file instead of
 * source text: passing that virtual file to [FileDocumentManager.getDocument]
 * makes `MockFileDocumentManagerImpl` call `LoadTextUtil` ->
 * `ClsFileImpl.decompile`, which needs `DefaultProjectFactory`. That factory is
 * not initialized in the Kotlin Analysis API standalone environment, so it
 * throws a [NullPointerException].
 *
 * Use this property for declaration-side locations that are not guaranteed to
 * belong to the analyzed source tree. It returns 0 when no source document is
 * available (compiled class files and non-local virtual files).
 */
val PsiElement.safeStartLine: Int
    get() {
        val virtualFile = sourceVirtualFileOrNull() ?: return 0
        return fileDocumentManager.getDocument(virtualFile)
            ?.getLineNumber(this.startOffset)
            ?.let { it + 1 } ?: 0
    }

/**
 * Source start line for PSI elements in local source files.
 *
 * Delegates to [safeStartLine] so compiled library elements cannot trigger
 * class-file decompilation through [FileDocumentManager].
 */
val PsiElement.startLine: Int
    get() = safeStartLine

val PsiElement.endLine: Int
    get() {
        val virtualFile = sourceVirtualFileOrNull() ?: return 0
        return fileDocumentManager.getDocument(virtualFile)
            ?.getLineNumber(this.endOffset)
            ?.let { it + 1 } ?: 0
    }

val KtFile.lineCount: Int
    get() {
        val virtualFile = sourceVirtualFileOrNull() ?: return 0
        return fileDocumentManager.getDocument(virtualFile)?.lineCount?.let { it + 1 } ?: 0
    }

val PsiJavaFile.lineCount: Int
    get() {
        val virtualFile = sourceVirtualFileOrNull() ?: return 0
        return fileDocumentManager.getDocument(virtualFile)?.lineCount?.let { it + 1 } ?: 0
    }

/**
 * Returns the local source virtual file backing this PSI element, or `null` for
 * compiled class-file PSI / non-local files. Keeping this check central prevents
 * callers of line utilities from entering class-file decompilation in standalone
 * analysis sessions.
 */
private fun PsiElement.sourceVirtualFileOrNull(): VirtualFile? {
    if (this is PsiCompiledElement) return null
    val file = containingFile ?: return null
    if (file is PsiCompiledFile) return null
    val virtualFile = file.virtualFile ?: return null
    if (!virtualFile.isInLocalFileSystem) return null
    return virtualFile
}

val fileDocumentManager by lazy { FileDocumentManager.getInstance() }