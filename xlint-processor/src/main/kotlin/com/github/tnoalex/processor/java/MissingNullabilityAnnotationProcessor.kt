package com.github.tnoalex.processor.java

import com.github.tnoalex.issues.Severity
import com.github.tnoalex.issues.java.MissingNullabilityAnnotationIssue
import com.github.tnoalex.processor.utils.filePath
import com.github.tnoalex.processor.utils.startPosition
import com.intellij.lang.Language
import com.intellij.lang.java.JavaLanguage
import com.intellij.psi.JavaRecursiveElementVisitor
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiField
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiPrimitiveType
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypes
import io.github.xyzboom.xlint.XLintContext
import io.github.xyzboom.xlint.analysis.issueAnchorOf
import io.github.xyzboom.xlint.annotations.Processor
import io.github.xyzboom.xlint.processor.IJavaProcessor

@Processor
class MissingNullabilityAnnotationProcessor: IJavaProcessor {
    override val severity: Severity = Severity.SUGGESTION

    override val supportLanguage: List<Language>
        get() = listOf(JavaLanguage.INSTANCE)

    companion object {
        /**
         * Fully qualified names of declaration/type-use nullability annotations
         * from common Java/Kotlin annotation ecosystems.
         */
        private val NULLABILITY_ANNOTATIONS = setOf(
            // JetBrains
            "org.jetbrains.annotations.Nullable",
            "org.jetbrains.annotations.NotNull",
            "org.jetbrains.annotations.UnknownNullness",
            // JSR-305 / FindBugs / SpotBugs
            "javax.annotation.Nullable",
            "javax.annotation.Nonnull",
            "javax.annotation.CheckForNull",
            "edu.umd.cs.findbugs.annotations.Nullable",
            "edu.umd.cs.findbugs.annotations.NonNull",
            "edu.umd.cs.findbugs.annotations.CheckForNull",
            "edu.umd.cs.findbugs.annotations.UnknownNullness",
            // Jakarta
            "jakarta.annotation.Nullable",
            "jakarta.annotation.Nonnull",
            // Android / AndroidX
            "androidx.annotation.Nullable",
            "androidx.annotation.NonNull",
            "androidx.annotation.RecentlyNullable",
            "androidx.annotation.RecentlyNonNull",
            "android.support.annotation.Nullable",
            "android.support.annotation.NonNull",
            // Checker Framework
            "org.checkerframework.checker.nullness.qual.Nullable",
            "org.checkerframework.checker.nullness.qual.NonNull",
            "org.checkerframework.checker.nullness.qual.MonotonicNonNull",
            "org.checkerframework.checker.nullness.qual.PolyNull",
            "org.checkerframework.checker.nullness.compatqual.NullableDecl",
            "org.checkerframework.checker.nullness.compatqual.NonNullDecl",
            "org.checkerframework.checker.nullness.compatqual.NullableType",
            "org.checkerframework.checker.nullness.compatqual.NonNullType",
            // JSpecify
            "org.jspecify.annotations.Nullable",
            "org.jspecify.annotations.NonNull",
            "org.jspecify.annotations.NullMarked",
            "org.jspecify.annotations.NullUnmarked",
            // Lombok
            "lombok.NonNull",
            // Spring
            "org.springframework.lang.Nullable",
            "org.springframework.lang.NonNull",
            "org.springframework.lang.NonNullApi",
            "org.springframework.lang.NonNullFields",
            // Eclipse JDT
            "org.eclipse.jdt.annotation.Nullable",
            "org.eclipse.jdt.annotation.NonNull",
            "org.eclipse.jdt.annotation.NonNullByDefault",
            // ReactiveX
            "io.reactivex.annotations.Nullable",
            "io.reactivex.annotations.NonNull",
            "io.reactivex.rxjava3.annotations.Nullable",
            "io.reactivex.rxjava3.annotations.NonNull",
            // JAXB / other common annotations
            "com.sun.istack.NotNull",
            "com.sun.istack.Nullable",
            "io.micronaut.core.annotation.Nullable",
            "io.micronaut.core.annotation.NonNull",
            "io.vertx.codegen.annotations.Nullable",
        )

        private val NULL_MARKED_ANNOTATIONS = setOf(
            "org.jspecify.annotations.NullMarked",
            "org.eclipse.jdt.annotation.NonNullByDefault",
            "org.springframework.lang.NonNullApi",
            "org.springframework.lang.NonNullFields",
        )

        private fun annotationQualifiedName(annotation: PsiAnnotation): String? {
            val qualifiedName: String? = annotation.qualifiedName
            if (qualifiedName != null && '.' in qualifiedName) return qualifiedName
            val reference = annotation.nameReferenceElement ?: return null
            val referenceText = reference.text
            if ('.' in referenceText) return referenceText
            val raw = referenceText.substringAfterLast('.')
            val file = annotation.containingFile as? PsiJavaFile
            val wildcardPackages = ArrayList<String>()
            file?.importList?.allImportStatements?.forEach { statement ->
                val importReference = statement.importReference
                val qualifiedName: String? = importReference?.qualifiedName
                val textName: String? = importReference?.text?.trim()
                val statementName: String? = Regex("^import\\s+(?:static\\s+)?([^;]+);")
                    .find(statement.text)?.groupValues?.get(1)?.trim()
                val imported = qualifiedName ?: textName ?: statementName ?: return@forEach
                if (statement.isOnDemand) {
                    wildcardPackages.add(imported.removeSuffix(".*"))
                } else if (imported.substringAfterLast('.') == raw) {
                    return imported
                }
            }
            val filePackage = file?.packageName
            if (!filePackage.isNullOrEmpty()) {
                val samePackage = "$filePackage.$raw"
                if (samePackage in NULLABILITY_ANNOTATIONS || samePackage in NULL_MARKED_ANNOTATIONS) {
                    return samePackage
                }
            }
            val wildcardCandidates = NULLABILITY_ANNOTATIONS.filter { candidate ->
                candidate.substringAfterLast('.') == raw &&
                    candidate.substringBeforeLast('.') in wildcardPackages
            }
            return wildcardCandidates.singleOrNull()
        }

        private fun isNullabilityAnnotation(annotation: PsiAnnotation): Boolean =
            annotationQualifiedName(annotation) in NULLABILITY_ANNOTATIONS

        private fun isNullMarkedAnnotation(annotation: PsiAnnotation): Boolean =
            annotationQualifiedName(annotation) in NULL_MARKED_ANNOTATIONS

        private fun PsiModifierListOwner.isInNullMarkedScope(): Boolean {
            if (annotations.any(::isNullMarkedAnnotation)) return true
            var currentClass: PsiClass? = (this as? PsiMember)?.containingClass
            while (currentClass != null) {
                if (currentClass.annotations.any(::isNullMarkedAnnotation)) return true
                currentClass = currentClass.containingClass
            }
            return false
        }

        private fun PsiType.requiresNullabilityAnnotation(): Boolean =
            this !is PsiPrimitiveType && this != PsiTypes.voidType()

        private fun PsiField.missingNullabilityPosition(): Pair<Int, Int>? {
            if (this is PsiEnumConstant) return null
            if (isInNullMarkedScope()) return null
            val fieldType = type
            if (!fieldType.requiresNullabilityAnnotation()) return null
            val annotated = annotations.any(::isNullabilityAnnotation) ||
                fieldType.annotations.any(::isNullabilityAnnotation)
            if (annotated) return null
            return nameIdentifier.startPosition
        }
    }

    context(context: XLintContext)
    override fun process(file: PsiJavaFile) {
        file.accept(object: JavaRecursiveElementVisitor() {
            override fun visitMethod(method: PsiMethod) {
                if (!method.isInNullMarkedScope()) {
                    if (!method.isConstructor) {
                        val returnType = method.returnType
                        if (returnType != null && returnType.requiresNullabilityAnnotation()) {
                            val annotated = method.annotations.any(::isNullabilityAnnotation) ||
                                returnType.annotations.any(::isNullabilityAnnotation)
                            if (!annotated) {
                                val position = method.returnTypeElement?.startPosition
                                    ?: method.nameIdentifier?.startPosition
                                    ?: method.startPosition
                                context.reportIssue(
                                    MissingNullabilityAnnotationIssue(
                                        file.filePath,
                                        method.containingClass?.qualifiedName,
                                        method.name,
                                        position,
                                        "return",
                                        anchor = issueAnchorOf(method)
                                    )
                                )
                            }
                        }
                    }
                    for ((index, parameter) in method.parameterList.parameters.withIndex()) {
                        val parameterType = parameter.type
                        if (!parameterType.requiresNullabilityAnnotation()) continue
                        val annotated = parameter.annotations.any(::isNullabilityAnnotation) ||
                            parameterType.annotations.any(::isNullabilityAnnotation)
                        if (annotated) continue
                        val position = parameter.nameIdentifier?.startPosition ?: parameter.startPosition
                        context.reportIssue(
                            MissingNullabilityAnnotationIssue(
                                file.filePath,
                                method.containingClass?.qualifiedName,
                                method.name,
                                position,
                                "parameter",
                                index,
                                parameter.name,
                                anchor = issueAnchorOf(method)
                            )
                        )
                    }
                }
                super.visitMethod(method)
            }

            override fun visitField(field: PsiField) {
                val position = field.missingNullabilityPosition()
                if (position != null) {
                    context.reportIssue(
                        MissingNullabilityAnnotationIssue(
                            file.filePath,
                            field.containingClass?.qualifiedName,
                            field.name,
                            position,
                            "field",
                            anchor = issueAnchorOf(field)
                        )
                    )
                }
                super.visitField(field)
            }
        })
    }
}
