package com.github.tnoalex.processor.kotlin.withJava

import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.kotlin.withJava.internalExpose.JavaExtendOrImplInternalKotlinIssue
import com.github.tnoalex.issues.kotlin.withJava.internalExpose.JavaParameterInternalKotlinIssue
import com.github.tnoalex.issues.kotlin.withJava.internalExpose.JavaReturnInternalKotlinIssue
import com.github.tnoalex.processor.utils.*
import com.intellij.lang.Language
import com.intellij.lang.java.JavaLanguage
import com.intellij.lang.jvm.JvmModifier
import com.intellij.psi.*
import com.intellij.psi.util.PsiTreeUtil
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.annotations.Processor
import io.github.xyzboom.xlint.processor.IJavaProcessor
import io.github.xyzboom.xlint.visitor.JavaXLintRecursiveElementVisitor
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.javaInterop.KaElementJavaView
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.slf4j.LoggerFactory

@Processor
class InternalExposedProcessor : IJavaProcessor {
    override val severity: Severity = Severity.CODE_SMELL
    override val supportLanguage: List<Language>
        get() = listOf(JavaLanguage.INSTANCE, KotlinLanguage.INSTANCE)

    context(context: XLintContext)
    override fun process(file: PsiJavaFile) {
        file.accept(JavaClassVisitor(context))
    }

    private class JavaClassVisitor(context: XLintContext) : JavaXLintRecursiveElementVisitor(context) {
        override fun visitMethod(method: PsiMethod) {
            if (!isAllPublic(method)) return
            checkMethodReturnType(method)
            checkMethodParameters(method)
            super.visitMethod(method)
        }

        override fun visitClass(aClass: PsiClass) {
            checkExtendOrImpl(aClass)
            super.visitClass(aClass)
        }

        /**
         * check if a [PsiClass] which resolved **from [PsiClassType]** is a Kotlin internal class.
         */
        @OptIn(KaExperimentalApi::class)
        fun isKtInternal(psiClass: PsiClass): Boolean {
            if (psiClass !is KaElementJavaView) return false
            val kotlinOrigin = psiClass.kotlinOrigin ?: let {
                logger.kotlinOriginCanNotResolveWarn("class", psiClass)
                return false
            }
            if (kotlinOrigin !is KtModifierListOwner) return false
            return kotlinOrigin.hasModifier(KtTokens.INTERNAL_KEYWORD)
        }


        fun checkMethodParameters(method: PsiMethod) {
            val parameters = method.parameterList.parameters
            val exposedParameters = arrayListOf<Pair<Int, List<PsiClass>>>()
            for ((index, param) in parameters.withIndex()) {
                val paramType = param.type
                val exposedTypes = mutableListOf<PsiClass>()
                if (paramType is PsiClassType) {
                    collectRecursively(paramType, exposedTypes, ::isKtInternal)
                }
                if (exposedTypes.isNotEmpty()) {
                    exposedParameters.add(index to exposedTypes)
                }
            }
            if (exposedParameters.isEmpty()) return
            for ((index, exposedTypes) in exposedParameters) {
                val parameter = parameters[index]
                context.reportIssue(
                    JavaParameterInternalKotlinIssue(
                        hashSetOf(
                            method.containingFile?.virtualFile?.path ?: "unknown java file",
                        ).apply {
                            addAll(
                                exposedTypes.map {
                                    it.containingFile?.virtualFile?.path ?: "unknown kotlin file"
                                }
                            )
                        },
                        method.containingClass?.qualifiedName ?: "anonymous java class name",
                        method.name,
                        parameter.nameIdentifier?.startPosition ?: parameter.startPosition,
                        listOf(index),
                        listOf(
                            exposedTypes.map {
                                it.qualifiedName ?: "anonymous kotlin class name"
                            }.toSet()
                        )
                    )
                )
            }
        }

        fun checkMethodReturnType(method: PsiMethod) {
            val returnType = method.returnType ?: return
            if (returnType !is PsiClassType) return
            val exposedTypes = mutableListOf<PsiClass>()
            collectRecursively(returnType, exposedTypes, ::isKtInternal)
            if (exposedTypes.isNotEmpty()) {
                context.reportIssue(
                    JavaReturnInternalKotlinIssue(
                        hashSetOf(
                            method.containingFile?.virtualFile?.path ?: "unknown java file"
                        ).apply {
                            addAll(
                                exposedTypes.map {
                                    it.containingFile?.virtualFile?.path ?: "unknown kotlin file"
                                }
                            )
                        },
                        method.containingClass?.qualifiedName ?: "anonymous java class name",
                        method.name,
                        method.returnTypeElement?.startPosition ?: method.startPosition,
                        exposedTypes.map {
                            it.qualifiedName ?: "anonymous kotlin class name"
                        }.toSet()
                    )
                )
            }
        }

        fun checkExtendOrImpl(aClass: PsiClass) {
            if (!isAllPublic(aClass)) return
            fun checkDirectType(type: PsiClassType?, ref: PsiElement?) {
                if (type == null) return
                val exposedTypes = mutableListOf<PsiClass>()
                collectRecursively(type, exposedTypes, ::isKtInternal)
                if (exposedTypes.isEmpty()) return
                val position = ref?.startPosition
                    ?: aClass.nameIdentifier?.startPosition
                    ?: aClass.startPosition
                context.reportIssue(
                    JavaExtendOrImplInternalKotlinIssue(
                        hashSetOf(aClass.filePath).apply {
                            addAll(exposedTypes.map { it.filePath })
                        },
                        aClass.qualifiedName ?: let {
                            logger.nameCanNotResolveWarn("class", aClass)
                            "unknown java class"
                        },
                        exposedTypes.map { it.qualifiedName ?: "anonymous kotlin class" }.toHashSet(),
                        position
                    )
                )
            }
            val extendsList = aClass.extendsList
            val extendsTypes = aClass.extendsListTypes
            if (extendsList != null) {
                val refs = extendsList.referenceElements
                for (index in extendsTypes.indices) {
                    checkDirectType(extendsTypes[index], refs.getOrNull(index))
                }
            }
            val implementsList = aClass.implementsList
            val implementsTypes = aClass.implementsListTypes
            if (implementsList != null) {
                val refs = implementsList.referenceElements
                for (index in implementsTypes.indices) {
                    checkDirectType(implementsTypes[index], refs.getOrNull(index))
                }
            }
        }
    }

    companion object {
        private fun isAllPublic(element: PsiModifierListOwner): Boolean {
            if (!element.hasModifier(JvmModifier.PUBLIC)) return false
            val parent = PsiTreeUtil.getParentOfType(element, PsiClass::class.java)
            return if (parent == null) true
            else {
                parent.hasModifier(JvmModifier.PUBLIC) && isAllPublic(parent)
            }
        }

        @JvmStatic
        private val logger = LoggerFactory.getLogger(InternalExposedProcessor::class.java)
    }
}