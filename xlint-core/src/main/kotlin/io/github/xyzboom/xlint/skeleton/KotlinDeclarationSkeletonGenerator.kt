package io.github.xyzboom.xlint.skeleton

import com.github.tnoalex.parser.StandaloneCompilerEnvironmentContext
import com.github.tnoalex.specs.KotlinCompilerSpec
import com.intellij.psi.PsiMethod
import io.github.xyzboom.xlint.analysis.issueAnchorOf
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaCapturedType
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaIntersectionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.fullyExpandedType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.types.Variance
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/**
 * Generates Java-consumable Kotlin declaration skeletons (class files with
 * declaration signatures and Kotlin nullability annotations) from Kotlin
 * sources.
 *
 * Mixed Java/Kotlin modules need the Kotlin side available to javac/NullAway
 * before Java analysis can resolve calls from Java into Kotlin. This generator
 * emits only declarations (no executable Kotlin bodies) so the Java side can
 * analyze nullability without compiling or modifying user sources.
 */
object KotlinDeclarationSkeletonGenerator {
    const val JETBRAINS_NULLABLE = "Lorg/jetbrains/annotations/Nullable;"
    const val JETBRAINS_NONNULL = "Lorg/jetbrains/annotations/NotNull;"

    // Only immutable source facts may outlive the KAA session that emitted the method.
    data class CallableOrigin(
        val filePath: String,
        val fqName: String,
        val isFunction: Boolean,
        val returnClassId: ClassId,
    )

    data class SkeletonResult(
        val outputJar: Path,
        val classCount: Int,
        val methodCount: Int,
        val fieldCount: Int,
        private val origins: Map<String, CallableOrigin> = emptyMap(),
    ) {
        private val jarPath = outputJar.toAbsolutePath().normalize().toString().replace('\\', '/')

        fun originOf(method: PsiMethod): CallableOrigin? {
            val path = method.containingFile?.virtualFile?.path ?: return null
            if (!path.startsWith("$jarPath!/")) return null
            val anchor = issueAnchorOf(method)
            return origins["${anchor.owner}#${anchor.name}${anchor.descriptor}"]
        }
    }

    private fun KaSession.origin(declaration: KtCallableDeclaration, type: KaType): CallableOrigin? {
        val classId = (expandType(type) as? KaClassType)?.classId ?: return null
        return CallableOrigin(
            declaration.containingKtFile.virtualFile.path,
            declaration.fqName?.asString() ?: return null,
            declaration is KtNamedFunction,
            classId,
        )
    }

    fun generate(
        compilerSpec: KotlinCompilerSpec,
        outputJar: Path,
        additionalSourceRoots: List<Path> = emptyList(),
    ): SkeletonResult {
        val classes = LinkedHashMap<String, SkeletonClass>()
        StandaloneCompilerEnvironmentContext(compilerSpec, additionalSourceRoots).use { env ->
            env.runAnalyze {
                for (ktFile in env.ktSourceFiles) {
                    emitFile(ktFile, classes)
                }
            }
        }
        populateInnerClasses(classes)
        writeJar(classes, outputJar)
        return SkeletonResult(
            outputJar = outputJar,
            classCount = classes.size,
            methodCount = classes.values.sumOf { it.methods.size },
            fieldCount = classes.values.sumOf { it.fields.size },
            origins = buildMap {
                for (owner in classes.values) {
                    val name = owner.internalName.replace('/', '.').replace('$', '.')
                    for (method in owner.methods) {
                        val source = method.origin ?: continue
                        put("$name#${method.name}${method.descriptor}", source)
                    }
                }
            },
        )
    }

    private fun KaSession.emitFile(file: KtFile, classes: MutableMap<String, SkeletonClass>) {
        val packagePath = file.packageFqName.asString().replace('.', '/')
        val facadeSimpleName = facadeSimpleName(file)
        val facadeInternalName = if (packagePath.isEmpty()) facadeSimpleName else "$packagePath/$facadeSimpleName"
        val topLevelFunctions = file.declarations.filterIsInstance<KtNamedFunction>()
        val topLevelProperties = file.declarations.filterIsInstance<KtProperty>()
        val needsFacade = topLevelFunctions.any { it.symbol.visibility == KaSymbolVisibility.PUBLIC } ||
            topLevelProperties.any { it.symbol.visibility == KaSymbolVisibility.PUBLIC }
        val facade = if (needsFacade) {
            classes.getOrPut(facadeInternalName) {
                SkeletonClass(
                    internalName = facadeInternalName,
                    access = Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL or Opcodes.ACC_SUPER,
                    superName = "java/lang/Object",
                )
            }
        } else {
            null
        }
        for (function in topLevelFunctions) {
            emitFunction(
                function = function,
                owner = facade,
                static = true,
                outerForJvmStatic = null,
            )
        }
        for (property in topLevelProperties) {
            emitProperty(
                property = property,
                owner = facade,
                static = true,
                outerForJvmStatic = null,
            )
        }
        for (declaration in file.declarations) {
            when (declaration) {
                is KtClassOrObject -> emitClass(declaration, classes, parent = null)
                is KtEnumEntry -> Unit
                else -> Unit
            }
        }
    }

    private fun facadeSimpleName(file: KtFile): String {
        val jvmName = file.annotationEntries
            .firstOrNull { it.shortName?.asString() == "JvmName" }
            ?.valueArguments
            ?.firstOrNull()
            ?.getArgumentExpression()
            ?.let { it as? KtStringTemplateExpression }
            ?.entries
            ?.joinToString("") { it.text }
        return jvmName?.takeIf { it.isNotBlank() } ?: (file.name.removeSuffix(".kt") + "Kt")
    }

    private fun KaSession.emitClass(
        psi: KtClassOrObject,
        classes: MutableMap<String, SkeletonClass>,
        parent: SkeletonClass?,
    ) {
        val symbol = psi.classSymbol ?: return
        val classId = symbol.classId ?: return
        val internalName = classId.toInternalName()
        val isInner = psi is KtClass && psi.isInner()
        val classAccess = classAccess(symbol)
        val superName = superName(symbol)
        val interfaceTypes = interfaceTypes(symbol)
        val interfaces = LinkedHashSet<String>()
        val interfaceSignatures = ArrayList<String>()
        for (interfaceType in interfaceTypes) {
            val descriptor = typeDescriptor(interfaceType)
            val name = internalNameFromDescriptor(descriptor) ?: continue
            if (name == "kotlin/Any" || name == "java/lang/Object") continue
            if (interfaces.add(name)) {
                interfaceSignatures += typeSignature(interfaceType)
            }
        }
        val classSignature = classSignature(symbol, superName, interfaces.toList(), interfaceSignatures)
        val skeleton = SkeletonClass(
            internalName = internalName,
            access = classAccess,
            superName = superName,
            interfaces = interfaces,
            signature = classSignature,
        )
        skeleton.enclosingInternalName = parent?.internalName
        skeleton.innerSimpleName = symbol.name?.asString()
        skeleton.innerAccess = innerClassAccess(symbol, isInner)
        classes[internalName] = skeleton

        if (symbol.classKind == KaClassKind.OBJECT || symbol.classKind == KaClassKind.COMPANION_OBJECT) {
            skeleton.addField(
                SkeletonField(
                    access = Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
                    name = "INSTANCE",
                    descriptor = "L$internalName;",
                    nullable = false,
                )
            )
            if (symbol.classKind == KaClassKind.COMPANION_OBJECT && parent != null) {
                val companionName = symbol.name?.asString() ?: "Companion"
                parent.addField(
                    SkeletonField(
                        access = Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
                        name = companionName,
                        descriptor = "L$internalName;",
                        nullable = false,
                    )
                )
            }
        }

        if (symbol.classKind == KaClassKind.ENUM_CLASS) {
            for (entry in psi.declarations.filterIsInstance<KtEnumEntry>()) {
                val entryName = entry.name ?: continue
                skeleton.addField(
                    SkeletonField(
                        access = Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL or Opcodes.ACC_ENUM,
                        name = entryName,
                        descriptor = "L$internalName;",
                        nullable = false,
                    )
                )
            }
        }

        if (psi is KtClass && symbol.classKind != KaClassKind.INTERFACE &&
            symbol.classKind != KaClassKind.ANNOTATION_CLASS
        ) {
            val outerName = if (isInner) parent?.internalName else null
            val primary = psi.primaryConstructor
            if (primary != null) {
                emitConstructor(primary, skeleton, outerName)
                for (parameter in primary.valueParameters) {
                    if (parameter.hasValOrVar()) {
                        emitConstructorProperty(parameter, skeleton)
                    }
                }
            } else if (psi.secondaryConstructors.isEmpty()) {
                addDefaultConstructor(skeleton, symbol, outerName)
            }
            for (constructor in psi.secondaryConstructors) {
                emitConstructor(constructor, skeleton, outerName)
            }
        } else if (psi is KtClass && symbol.classKind == KaClassKind.INTERFACE) {
            if (psi.primaryConstructor == null && psi.secondaryConstructors.isEmpty()) {
                addDefaultConstructor(skeleton, symbol, null)
            }
        }

        for (declaration in psi.declarations) {
            when (declaration) {
                is KtNamedFunction -> {
                    val jvmStatic = hasAnnotation(declaration, "JvmStatic")
                    emitFunction(
                        function = declaration,
                        owner = skeleton,
                        static = jvmStatic && symbol.classKind == KaClassKind.OBJECT,
                        outerForJvmStatic = parent.takeIf {
                            jvmStatic && symbol.classKind == KaClassKind.COMPANION_OBJECT
                        },
                    )
                }
                is KtProperty -> {
                    val jvmStatic = hasAnnotation(declaration, "JvmStatic")
                    emitProperty(
                        property = declaration,
                        owner = skeleton,
                        static = jvmStatic && symbol.classKind == KaClassKind.OBJECT,
                        outerForJvmStatic = parent.takeIf {
                            jvmStatic && symbol.classKind == KaClassKind.COMPANION_OBJECT
                        },
                    )
                }
                is KtClassOrObject -> emitClass(declaration, classes, parent = skeleton)
                else -> Unit
            }
        }
    }

    private fun KaSession.emitConstructor(
        constructor: KtConstructor<*>,
        owner: SkeletonClass,
        outerInternalName: String?,
    ) {
        val prefix = ArrayList<ParamSpec>()
        if (outerInternalName != null) {
            prefix += ParamSpec(
                descriptor = "L$outerInternalName;",
                signature = "L$outerInternalName;",
                nullable = null,
                name = "this\$0",
                hasDefault = false,
            )
        }
        val valueParams = constructor.valueParameters.map { parameter ->
            val parameterSymbol = parameter.symbol as? KaValueParameterSymbol
            val type = parameter.symbol.returnType
            val isVararg = parameterSymbol?.isVararg == true
            val hasDefault = parameterSymbol?.hasDefaultValue == true
            val descriptor = typeDescriptor(type, isVararg = isVararg)
            val signature = if (isVararg) {
                "[" + typeSignature(type, boxed = false)
            } else {
                typeSignature(type, boxed = false)
            }
            ParamSpec(
                descriptor = descriptor,
                signature = signature,
                nullable = if (isVararg) false else nullability(type),
                name = parameter.name.orEmpty(),
                hasDefault = hasDefault,
            )
        }
        val overloads = overloadParamLists(
            prefix = prefix,
            valueParams = valueParams,
            suffix = emptyList(),
            jvmOverloads = hasAnnotation(constructor, "JvmOverloads"),
        )
        val constructorAccess = accessForVisibility(constructor.symbol.visibility)
        for (params in overloads) {
            val descriptor = "(${params.joinToString("") { it.descriptor }})V"
            val signature = signatureOrNull(
                parameterSignatures = params.map { it.signature },
                parameterDescriptors = params.map { it.descriptor },
                returnSignature = "V",
                returnDescriptor = "V",
            )
            owner.addMethod(
                SkeletonMethod(
                    access = constructorAccess,
                    name = "<init>",
                    descriptor = descriptor,
                    returnNullable = null,
                    parameters = params
                        .drop(if (outerInternalName != null) 1 else 0)
                        .map { SkeletonParam(it.descriptor, it.nullable, it.name) },
                    isConstructor = true,
                    signature = signature,
                    annotableParameterCount = if (outerInternalName != null) params.size - 1 else null,
                )
            )
        }
    }

    private fun addDefaultConstructor(
        owner: SkeletonClass,
        classSymbol: KaClassSymbol,
        outerInternalName: String?,
    ) {
        val prefix = if (outerInternalName != null) {
            listOf(
                ParamSpec(
                    descriptor = "L$outerInternalName;",
                    signature = "L$outerInternalName;",
                    nullable = null,
                    name = "this\$0",
                    hasDefault = false,
                )
            )
        } else {
            emptyList()
        }
        owner.addMethod(
            SkeletonMethod(
                access = accessForVisibility(classSymbol.visibility),
                name = "<init>",
                descriptor = "(${prefix.joinToString("") { it.descriptor }})V",
                returnNullable = null,
                parameters = emptyList(),
                isConstructor = true,
            )
        )
    }

    private fun KaSession.emitConstructorProperty(parameter: KtParameter, owner: SkeletonClass) {
        val name = parameter.name ?: return
        val type = parameter.symbol.returnType
        val descriptor = typeDescriptor(type)
        val typeSignature = typeSignature(type)
        val nullable = nullability(type)
        val visibility = parameter.symbol.visibility
        if (visibility != KaSymbolVisibility.PUBLIC && visibility != KaSymbolVisibility.PROTECTED) return
        val access = if (visibility == KaSymbolVisibility.PROTECTED) Opcodes.ACC_PROTECTED else Opcodes.ACC_PUBLIC
        val jvmField = hasAnnotation(parameter, "JvmField")
        if (jvmField) {
            owner.addField(
                SkeletonField(
                    access = access,
                    name = name,
                    descriptor = descriptor,
                    nullable = nullable,
                    signature = typeSignature.takeIf { it != descriptor },
                )
            )
        } else {
            val getterName = getterName(name, descriptor)
            owner.addMethod(
                SkeletonMethod(
                    access = access,
                    name = getterName,
                    descriptor = "()$descriptor",
                    origin = origin(parameter, type),
                    returnNullable = nullable,
                    signature = "()$typeSignature".takeIf { it != "()$descriptor" },
                )
            )
            if (parameter.valOrVarKeyword?.text == "var") {
                val setterName = setterName(name)
                owner.addMethod(
                    SkeletonMethod(
                        access = access,
                        name = setterName,
                        descriptor = "($descriptor)V",
                        parameters = listOf(SkeletonParam(descriptor, nullable, name)),
                        signature = "($typeSignature)V".takeIf { it != "($descriptor)V" },
                    )
                )
            }
        }
    }

    private fun KaSession.emitFunction(
        function: KtNamedFunction,
        owner: SkeletonClass?,
        static: Boolean,
        outerForJvmStatic: SkeletonClass?,
    ) {
        if (owner == null) return
        val symbol = function.symbol as? KaNamedFunctionSymbol ?: return
        if (symbol.visibility != KaSymbolVisibility.PUBLIC &&
            symbol.visibility != KaSymbolVisibility.PROTECTED
        ) return
        if (function.name == null) return

        val prefix = ArrayList<ParamSpec>()
        symbol.receiverParameter?.let { receiver ->
            val type = receiver.returnType
            prefix += ParamSpec(
                descriptor = typeDescriptor(type),
                signature = typeSignature(type),
                nullable = nullability(type),
                name = "\$this",
                hasDefault = false,
            )
        }
        val valueParams = symbol.valueParameters.map { parameter ->
            val type = parameter.returnType
            val isVararg = parameter.isVararg
            ParamSpec(
                descriptor = typeDescriptor(type, isVararg = isVararg),
                signature = if (isVararg) "[" + typeSignature(type, boxed = false) else typeSignature(type, boxed = false),
                nullable = if (isVararg) false else nullability(type),
                name = parameter.name.asString(),
                hasDefault = parameter.hasDefaultValue,
            )
        }
        val returnType = if (symbol.isSuspend) null else symbol.returnType
        val returnDescriptor = if (symbol.isSuspend) {
            "Ljava/lang/Object;"
        } else {
            typeDescriptor(returnType, isReturn = true)
        }
        val suffix = if (symbol.isSuspend) {
            val returnSignature = typeSignature(returnType, boxed = true)
            listOf(
                ParamSpec(
                    descriptor = "Lkotlin/coroutines/Continuation;",
                    signature = "Lkotlin/coroutines/Continuation<-$returnSignature>;",
                    nullable = true,
                    name = "continuation",
                    hasDefault = false,
                )
            )
        } else {
            emptyList()
        }
        val returnSignature = if (symbol.isSuspend) "Ljava/lang/Object;" else typeSignature(returnType, isReturn = true)
        val nullable = if (symbol.isSuspend) null else nullability(returnType)
        val typeParameters = typeParameterSignatures(symbol.typeParameters)
        val access = accessForVisibility(symbol.visibility) or
            (if (static) Opcodes.ACC_STATIC else 0) or
            (if (owner.isInterface() || symbol.modality == KaSymbolModality.ABSTRACT) Opcodes.ACC_ABSTRACT else 0)
        val methodName = jvmName(function, symbol.name.asString())
        val overloads = overloadParamLists(
            prefix = prefix,
            valueParams = valueParams,
            suffix = suffix,
            jvmOverloads = hasAnnotation(function, "JvmOverloads"),
        )
        for (params in overloads) {
            val descriptor = "(${params.joinToString("") { it.descriptor }})$returnDescriptor"
            val signature = signatureOrNull(
                parameterSignatures = params.map { it.signature },
                parameterDescriptors = params.map { it.descriptor },
                returnSignature = returnSignature,
                returnDescriptor = returnDescriptor,
                typeParameters = typeParameters,
            )
            val method = SkeletonMethod(
                access = access,
                name = methodName,
                descriptor = descriptor,
                origin = origin(function, symbol.returnType),
                returnNullable = nullable,
                parameters = params.map { SkeletonParam(it.descriptor, it.nullable, it.name) },
                signature = signature,
            )
            owner.addMethod(method)
            if (outerForJvmStatic != null) {
                outerForJvmStatic.addMethod(
                    method.copy(
                        access = method.access or Opcodes.ACC_STATIC,
                        name = methodName,
                    )
                )
            }
        }
    }

    private fun KaSession.emitProperty(
        property: KtProperty,
        owner: SkeletonClass?,
        static: Boolean,
        outerForJvmStatic: SkeletonClass?,
    ) {
        if (owner == null) return
        val symbol = property.symbol as? KaPropertySymbol ?: return
        if (symbol.visibility != KaSymbolVisibility.PUBLIC &&
            symbol.visibility != KaSymbolVisibility.PROTECTED
        ) return
        val name = property.name ?: return
        val type = symbol.returnType
        val descriptor = typeDescriptor(type)
        val typeSignature = typeSignature(type)
        val nullable = nullability(type)
        val access = accessForVisibility(symbol.visibility) or
            (if (owner.isInterface() || symbol.modality == KaSymbolModality.ABSTRACT) Opcodes.ACC_ABSTRACT else 0)
        val isConst = property.hasModifier(KtTokens.CONST_KEYWORD)
        if (isConst) {
            owner.addField(
                SkeletonField(
                    access = access or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
                    name = name,
                    descriptor = descriptor,
                    nullable = nullable,
                    signature = typeSignature.takeIf { it != descriptor },
                )
            )
            return
        }
        if (hasAnnotation(property, "JvmField")) {
            val field = SkeletonField(
                access = access or (if (static) Opcodes.ACC_STATIC else 0),
                name = name,
                descriptor = descriptor,
                nullable = nullable,
                signature = typeSignature.takeIf { it != descriptor },
            )
            owner.addField(field)
            if (outerForJvmStatic != null) {
                outerForJvmStatic.addField(field.copy(access = field.access or Opcodes.ACC_STATIC))
            }
            return
        }

        val getterName = property.getter?.let { jvmName(it, getterName(name, descriptor)) }
            ?: getterName(name, descriptor)
        val getter = SkeletonMethod(
            access = access or (if (static) Opcodes.ACC_STATIC else 0),
            name = getterName,
            descriptor = "()$descriptor",
            origin = origin(property, type),
            returnNullable = nullable,
            signature = "()$typeSignature".takeIf { it != "()$descriptor" },
        )
        owner.addMethod(getter)
        if (outerForJvmStatic != null) {
            outerForJvmStatic.addMethod(getter.copy(access = getter.access or Opcodes.ACC_STATIC))
        }
        if (!symbol.isVal && symbol.hasSetter) {
            val setterName = setterName(name)
            val setter = SkeletonMethod(
                access = access or (if (static) Opcodes.ACC_STATIC else 0),
                name = setterName,
                descriptor = "($descriptor)V",
                parameters = listOf(SkeletonParam(descriptor, nullable, name)),
                signature = "($typeSignature)V".takeIf { it != "($descriptor)V" },
            )
            owner.addMethod(setter)
            if (outerForJvmStatic != null) {
                outerForJvmStatic.addMethod(setter.copy(access = setter.access or Opcodes.ACC_STATIC))
            }
        }
    }

    private fun overloadParamLists(
        prefix: List<ParamSpec>,
        valueParams: List<ParamSpec>,
        suffix: List<ParamSpec>,
        jvmOverloads: Boolean,
    ): List<List<ParamSpec>> {
        val result = ArrayList<List<ParamSpec>>()
        result += prefix + valueParams + suffix
        if (!jvmOverloads) return result
        var trailingDefaults = 0
        for (index in valueParams.indices.reversed()) {
            if (valueParams[index].hasDefault) {
                trailingDefaults++
            } else {
                break
            }
        }
        for (drop in 1..trailingDefaults) {
            result += prefix + valueParams.take(valueParams.size - drop) + suffix
        }
        return result
    }

    private fun signatureOrNull(
        parameterSignatures: List<String>,
        parameterDescriptors: List<String>,
        returnSignature: String,
        returnDescriptor: String,
        typeParameters: String = "",
    ): String? {
        val parameterSignature = "(${parameterSignatures.joinToString("")})$returnSignature"
        val rawSignature = "(${parameterDescriptors.joinToString("")})$returnDescriptor"
        return if (typeParameters.isNotEmpty() || parameterSignature != rawSignature) {
            typeParameters + parameterSignature
        } else {
            null
        }
    }

    private fun populateInnerClasses(classes: Map<String, SkeletonClass>) {
        val nested = classes.values.filter { it.enclosingInternalName != null }
        for (skeleton in classes.values) {
            val ownTop = skeleton.internalName.substringBefore('$')
            for (inner in nested) {
                val innerTop = inner.internalName.substringBefore('$')
                if (ownTop != innerTop) continue
                val related = inner.internalName == skeleton.internalName ||
                    isAncestorName(inner.internalName, skeleton.internalName) ||
                    isAncestorName(skeleton.internalName, inner.internalName)
                if (!related) continue
                skeleton.addInnerClass(
                    InnerClassEntry(
                        name = inner.internalName,
                        outerName = inner.enclosingInternalName,
                        innerName = inner.innerSimpleName,
                        access = inner.innerAccess,
                    )
                )
            }
        }
    }

    private fun isAncestorName(ancestor: String, descendant: String): Boolean {
        return descendant.startsWith("$ancestor$")
    }

    private fun KaSession.typeDescriptor(type: KaType?, isReturn: Boolean = false, boxed: Boolean = false): String {
        if (type == null) return "Ljava/lang/Object;"
        val descriptor = when (type) {
            is KaDefinitelyNotNullType -> typeDescriptor(type.original, isReturn, boxed)
            is KaFlexibleType -> typeDescriptor(type.upperBound, isReturn, boxed)
            is KaCapturedType -> typeDescriptor(type.projection.type, isReturn, boxed)
            is KaIntersectionType -> typeDescriptor(type.conjuncts.firstOrNull(), isReturn, boxed)
            is KaTypeParameterType -> type.symbol.upperBounds.firstOrNull()?.let {
                typeDescriptor(it, isReturn, boxed)
            } ?: "Ljava/lang/Object;"
            is KaClassType -> classTypeDescriptor(type, isReturn, boxed)
            else -> "Ljava/lang/Object;"
        }
        return descriptor
    }

    private fun KaSession.typeDescriptor(type: KaType?, isVararg: Boolean): String {
        val base = typeDescriptor(type)
        return if (isVararg) arrayDescriptor(base) else base
    }

    private fun KaSession.arrayDescriptor(elementDescriptor: String): String {
        return when (elementDescriptor) {
            "Z" -> "[Z"
            "B" -> "[B"
            "S" -> "[S"
            "I" -> "[I"
            "J" -> "[J"
            "F" -> "[F"
            "D" -> "[D"
            "C" -> "[C"
            "V" -> "[Ljava/lang/Object;"
            else -> "[$elementDescriptor"
        }
    }

    private fun KaSession.classTypeDescriptor(
        type: KaClassType,
        isReturn: Boolean,
        boxed: Boolean,
    ): String {
        val expanded = expandType(type)
        if (expanded !== type) return typeDescriptor(expanded, isReturn, boxed)
        if (type is KaFunctionType) return "L${functionInternalName(type)};"
        val internalName = type.classId.toInternalName()
        val nullable = type.isMarkedNullable
        val mapped = when (internalName) {
            "kotlin/Boolean" -> if (nullable) "Ljava/lang/Boolean;" else "Z"
            "kotlin/Byte" -> if (nullable) "Ljava/lang/Byte;" else "B"
            "kotlin/Short" -> if (nullable) "Ljava/lang/Short;" else "S"
            "kotlin/Int" -> if (nullable) "Ljava/lang/Integer;" else "I"
            "kotlin/Long" -> if (nullable) "Ljava/lang/Long;" else "J"
            "kotlin/Float" -> if (nullable) "Ljava/lang/Float;" else "F"
            "kotlin/Double" -> if (nullable) "Ljava/lang/Double;" else "D"
            "kotlin/Char" -> if (nullable) "Ljava/lang/Character;" else "C"
            "kotlin/Unit" -> if (isReturn && !nullable) "V" else "Lkotlin/Unit;"
            "kotlin/Nothing" -> "Ljava/lang/Void;"
            "kotlin/Any" -> "Ljava/lang/Object;"
            "kotlin/String" -> "Ljava/lang/String;"
            "kotlin/CharSequence" -> "Ljava/lang/CharSequence;"
            "kotlin/Number" -> "Ljava/lang/Number;"
            "kotlin/Comparable" -> "Ljava/lang/Comparable;"
            "kotlin/Throwable" -> "Ljava/lang/Throwable;"
            "kotlin/Enum" -> "Ljava/lang/Enum;"
            "kotlin/Cloneable" -> "Ljava/lang/Cloneable;"
            "kotlin/Annotation", "kotlin/annotation/Annotation" -> "Ljava/lang/annotation/Annotation;"
            "kotlin/BooleanArray" -> "[Z"
            "kotlin/ByteArray" -> "[B"
            "kotlin/ShortArray" -> "[S"
            "kotlin/IntArray" -> "[I"
            "kotlin/LongArray" -> "[J"
            "kotlin/FloatArray" -> "[F"
            "kotlin/DoubleArray" -> "[D"
            "kotlin/CharArray" -> "[C"
            "kotlin/Array" -> {
                val element = type.typeArguments.firstOrNull()?.type
                return arrayDescriptor(typeDescriptor(element, isReturn = false, boxed = true))
            }
            "kotlin/collections/List", "kotlin/collections/MutableList" -> "Ljava/util/List;"
            "kotlin/collections/Set", "kotlin/collections/MutableSet" -> "Ljava/util/Set;"
            "kotlin/collections/Map", "kotlin/collections/MutableMap" -> "Ljava/util/Map;"
            "kotlin/collections/Map\$Entry",
            "kotlin/collections/MutableMap\$Entry",
            "kotlin/collections/MutableMap\$MutableEntry" -> "Ljava/util/Map\$Entry;"
            "kotlin/collections/Collection", "kotlin/collections/MutableCollection" -> "Ljava/util/Collection;"
            "kotlin/collections/Iterable", "kotlin/collections/MutableIterable" -> "Ljava/lang/Iterable;"
            "kotlin/collections/Iterator", "kotlin/collections/MutableIterator" -> "Ljava/util/Iterator;"
            "kotlin/collections/ListIterator", "kotlin/collections/MutableListIterator" -> "Ljava/util/ListIterator;"
            "kotlin/collections/ArrayList" -> "Ljava/util/ArrayList;"
            "kotlin/collections/HashMap" -> "Ljava/util/HashMap;"
            "kotlin/collections/LinkedHashMap" -> "Ljava/util/LinkedHashMap;"
            "kotlin/collections/HashSet" -> "Ljava/util/HashSet;"
            "kotlin/collections/LinkedHashSet" -> "Ljava/util/LinkedHashSet;"
            "kotlin/sequences/Sequence" -> "Lkotlin/sequences/Sequence;"
            else -> {
                if (internalName.startsWith("kotlin/Function") && internalName.removePrefix("kotlin/Function").all(Char::isDigit)) {
                    "Lkotlin/jvm/functions/Function${internalName.removePrefix("kotlin/Function")};"
                } else if (internalName.startsWith("kotlin/coroutines/SuspendFunction")) {
                    val suffix = internalName.removePrefix("kotlin/coroutines/SuspendFunction")
                    val arity = suffix.toIntOrNull()
                    if (arity != null) "Lkotlin/jvm/functions/Function${arity + 1};" else "L$internalName;"
                } else {
                    "L$internalName;"
                }
            }
        }
        return if (boxed) boxedDescriptor(mapped) else mapped
    }

    private fun boxedDescriptor(descriptor: String): String {
        return when (descriptor) {
            "Z" -> "Ljava/lang/Boolean;"
            "B" -> "Ljava/lang/Byte;"
            "S" -> "Ljava/lang/Short;"
            "I" -> "Ljava/lang/Integer;"
            "J" -> "Ljava/lang/Long;"
            "F" -> "Ljava/lang/Float;"
            "D" -> "Ljava/lang/Double;"
            "C" -> "Ljava/lang/Character;"
            "V" -> "Ljava/lang/Void;"
            else -> descriptor
        }
    }

    private fun KaSession.typeSignature(
        type: KaType?,
        isReturn: Boolean = false,
        boxed: Boolean = false,
    ): String {
        if (type == null) return "Ljava/lang/Object;"
        return when (type) {
            is KaDefinitelyNotNullType -> typeSignature(type.original, isReturn, boxed)
            is KaFlexibleType -> typeSignature(type.upperBound, isReturn, boxed)
            is KaCapturedType -> typeSignature(type.projection.type, isReturn, boxed)
            is KaIntersectionType -> typeSignature(type.conjuncts.firstOrNull(), isReturn, boxed)
            is KaTypeParameterType -> "T${type.name.asString()};"
            is KaClassType -> {
                val expanded = expandType(type)
                if (expanded !== type) return typeSignature(expanded, isReturn, boxed)
                if (type is KaFunctionType) return functionTypeSignature(type)
                if (type.classId.toInternalName() == "kotlin/Array") {
                    val element = type.typeArguments.firstOrNull()?.type
                    return "[" + typeSignature(element, boxed = true)
                }
                val descriptor = classTypeDescriptor(type, isReturn, boxed)
                if (descriptor.startsWith("[")) return descriptor
                if (descriptor.startsWith("L")) {
                    val internalName = internalNameFromDescriptor(descriptor) ?: return descriptor
                    val arguments = type.typeArguments
                    if (arguments.isEmpty()) return "L$internalName;"
                    val rendered = arguments.joinToString("") { projection ->
                        val projectedType = projection.type
                        if (projectedType == null) {
                            "*"
                        } else {
                            val variancePrefix = when ((projection as? KaTypeArgumentWithVariance)?.variance) {
                                Variance.IN_VARIANCE -> "-"
                                Variance.OUT_VARIANCE -> "+"
                                else -> ""
                            }
                            variancePrefix + typeSignature(projectedType, boxed = true)
                        }
                    }
                    return "L$internalName<$rendered>;"
                }
                return descriptor
            }
            else -> "Ljava/lang/Object;"
        }
    }

    private fun KaSession.functionInternalName(type: KaFunctionType): String {
        val receiverCount = if (type.hasReceiver) 1 else 0
        val arity = receiverCount + type.parameterTypes.size + if (type.isSuspend) 1 else 0
        return "kotlin/jvm/functions/Function$arity"
    }

    private fun KaSession.functionTypeSignature(type: KaFunctionType): String {
        val internalName = functionInternalName(type)
        val arguments = ArrayList<String>()
        if (type.hasReceiver) {
            arguments += typeSignature(type.receiverType, boxed = true)
        }
        for (parameterType in type.parameterTypes) {
            arguments += typeSignature(parameterType, boxed = true)
        }
        val returnTypeSignature = typeSignature(type.returnType, boxed = true)
        if (type.isSuspend) {
            arguments += "Lkotlin/coroutines/Continuation<-$returnTypeSignature>;"
            arguments += "Ljava/lang/Object;"
        } else {
            arguments += returnTypeSignature
        }
        return "L$internalName<${arguments.joinToString("")}>;"
    }

    private fun KaSession.typeParameterSignatures(parameters: List<KaTypeParameterSymbol>): String {
        if (parameters.isEmpty()) return ""
        return parameters.joinToString(prefix = "<", postfix = ">") { parameter ->
            val name = parameter.name.asString()
            val bounds = parameter.upperBounds
            if (bounds.isEmpty()) {
                "$name:Ljava/lang/Object;"
            } else {
                val boundSignatures = bounds.map { it to typeSignature(it) }
                val classBound = boundSignatures.firstOrNull { !isInterfaceType(it.first) }
                val builder = StringBuilder()
                builder.append(name).append(':')
                if (classBound != null) {
                    builder.append(classBound.second)
                }
                for ((boundType, boundSignature) in boundSignatures) {
                    if (boundType === classBound?.first) continue
                    builder.append(':').append(boundSignature)
                }
                builder.toString()
            }
        }
    }

    private fun KaSession.classSignature(
        symbol: KaClassSymbol,
        superName: String,
        interfaceNames: List<String>,
        interfaceSignatures: List<String>,
    ): String? {
        val typeParameterPart = typeParameterSignatures(symbol.typeParameters)
        val superSignature = when (symbol.classKind) {
            KaClassKind.INTERFACE, KaClassKind.ANNOTATION_CLASS -> "Ljava/lang/Object;"
            KaClassKind.ENUM_CLASS -> "Ljava/lang/Enum;"
            else -> symbol.superTypes.firstOrNull { isClassSupertype(it) }
                ?.let { typeSignature(it) }
                ?: "L$superName;"
        }
        val rawSuper = "L$superName;"
        val rawInterfaces = interfaceNames.joinToString("") { "L$it;" }
        val fullInterfaces = interfaceSignatures.joinToString("")
        val needsSignature = typeParameterPart.isNotEmpty() ||
            superSignature != rawSuper ||
            fullInterfaces != rawInterfaces
        if (!needsSignature) return null
        return typeParameterPart + superSignature + fullInterfaces
    }

    private fun KaSession.expandType(type: KaType): KaType {
        var current = type
        var guard = 0
        while (guard++ < 32) {
            val classType = current as? KaClassType ?: break
            val alias = classType.symbol as? KaTypeAliasSymbol ?: break
            val expanded = classType.fullyExpandedType
            val next = if (expanded !== classType) expanded else alias.expandedType
            if (next === current) break
            current = next
        }
        return current
    }

    private fun KaSession.isInterfaceType(type: KaType): Boolean {
        val expanded = expandType(type)
        val classType = expanded as? KaClassType ?: return false
        val classSymbol = classType.symbol as? KaClassSymbol ?: return false
        return classSymbol.classKind == KaClassKind.INTERFACE ||
            classSymbol.classKind == KaClassKind.ANNOTATION_CLASS
    }

    private fun KaSession.isClassSupertype(type: KaType): Boolean {
        val expanded = expandType(type)
        val classType = expanded as? KaClassType ?: return false
        val classSymbol = classType.symbol as? KaClassSymbol ?: return false
        return classSymbol.classKind != KaClassKind.INTERFACE &&
            classSymbol.classKind != KaClassKind.ANNOTATION_CLASS
    }

    private fun KaSession.interfaceTypes(symbol: KaClassSymbol): List<KaType> {
        val result = ArrayList<KaType>()
        for (superType in symbol.superTypes) {
            val expanded = expandType(superType)
            if (isInterfaceType(expanded)) {
                result += expanded
            }
        }
        return result
    }

    private fun KaSession.nullability(type: KaType?): Boolean? {
        if (type == null) return null
        return when (type) {
            is KaDefinitelyNotNullType -> false
            is KaFlexibleType -> null
            is KaCapturedType -> nullability(type.projection.type)
            is KaIntersectionType -> nullability(type.conjuncts.firstOrNull())
            is KaTypeParameterType -> null
            is KaClassType -> {
                val expanded = expandType(type)
                if (expanded !== type) return nullability(expanded)
                type.isMarkedNullable
            }
            else -> type.isMarkedNullable
        }
    }

    private fun KaSession.superName(symbol: KaClassSymbol): String {
        if (symbol.classKind == KaClassKind.INTERFACE ||
            symbol.classKind == KaClassKind.ANNOTATION_CLASS
        ) return "java/lang/Object"
        if (symbol.classKind == KaClassKind.ENUM_CLASS) return "java/lang/Enum"
        val superType = symbol.superTypes.firstOrNull { isClassSupertype(it) }
            ?: return "java/lang/Object"
        val descriptor = typeDescriptor(superType)
        val name = internalNameFromDescriptor(descriptor) ?: return "java/lang/Object"
        return if (name == "kotlin/Any" || name == "java/lang/Object") "java/lang/Object" else name
    }

    private fun internalNameFromDescriptor(descriptor: String): String? {
        return if (descriptor.startsWith("L") && descriptor.endsWith(";") && descriptor.length > 2) {
            descriptor.substring(1, descriptor.length - 1)
        } else {
            null
        }
    }

    private fun classAccess(symbol: KaClassSymbol): Int {
        var access = accessForVisibility(symbol.visibility)
        access = access or Opcodes.ACC_SUPER
        when (symbol.classKind) {
            KaClassKind.INTERFACE -> access = access or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT
            KaClassKind.ANNOTATION_CLASS -> access = access or Opcodes.ACC_INTERFACE or
                Opcodes.ACC_ABSTRACT or Opcodes.ACC_ANNOTATION
            KaClassKind.ENUM_CLASS -> access = access or Opcodes.ACC_ENUM
            KaClassKind.OBJECT, KaClassKind.COMPANION_OBJECT -> access = access or Opcodes.ACC_FINAL
            else -> {
                if (symbol.modality == KaSymbolModality.ABSTRACT) {
                    access = access or Opcodes.ACC_ABSTRACT
                } else if (symbol.modality == KaSymbolModality.FINAL) {
                    access = access or Opcodes.ACC_FINAL
                }
            }
        }
        return access
    }

    private fun innerClassAccess(symbol: KaClassSymbol, isInner: Boolean): Int {
        var access = when (symbol.visibility) {
            KaSymbolVisibility.PROTECTED -> Opcodes.ACC_PROTECTED
            KaSymbolVisibility.PRIVATE -> Opcodes.ACC_PRIVATE
            else -> Opcodes.ACC_PUBLIC
        }
        if (!isInner) access = access or Opcodes.ACC_STATIC
        when (symbol.classKind) {
            KaClassKind.INTERFACE -> access = access or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT
            KaClassKind.ANNOTATION_CLASS -> access = access or Opcodes.ACC_INTERFACE or
                Opcodes.ACC_ABSTRACT or Opcodes.ACC_ANNOTATION
            KaClassKind.ENUM_CLASS -> access = access or Opcodes.ACC_ENUM
            KaClassKind.OBJECT, KaClassKind.COMPANION_OBJECT -> access = access or Opcodes.ACC_FINAL
            else -> {
                if (symbol.modality == KaSymbolModality.ABSTRACT) {
                    access = access or Opcodes.ACC_ABSTRACT
                } else if (symbol.modality == KaSymbolModality.FINAL) {
                    access = access or Opcodes.ACC_FINAL
                }
            }
        }
        return access
    }

    private fun accessForVisibility(visibility: KaSymbolVisibility): Int {
        return when (visibility) {
            KaSymbolVisibility.PRIVATE -> Opcodes.ACC_PRIVATE
            KaSymbolVisibility.PROTECTED -> Opcodes.ACC_PROTECTED
            else -> Opcodes.ACC_PUBLIC
        }
    }

    private fun ClassId.toInternalName(): String {
        val packagePath = packageFqName.asString().replace('.', '/')
        val relative = relativeClassName.asString().replace('.', '$')
        return if (packagePath.isEmpty()) relative else "$packagePath/$relative"
    }

    private fun hasAnnotation(declaration: org.jetbrains.kotlin.psi.KtAnnotated?, simpleName: String): Boolean {
        return declaration?.annotationEntries?.any { it.shortName?.asString() == simpleName } == true
    }

    private fun jvmName(declaration: org.jetbrains.kotlin.psi.KtAnnotated, default: String): String {
        val raw = declaration.annotationEntries
            .firstOrNull { it.shortName?.asString() == "JvmName" }
            ?.valueArguments
            ?.firstOrNull()
            ?.getArgumentExpression()
            ?.let { it as? KtStringTemplateExpression }
            ?.entries
            ?.joinToString("") { it.text }
        return raw?.takeIf { it.isNotBlank() } ?: default
    }

    private fun getterName(name: String, descriptor: String): String {
        if (name.startsWith("is") && name.length > 2 && descriptor == "Z") return name
        return "get" + name.replaceFirstChar { it.uppercaseChar() }
    }

    private fun setterName(name: String): String {
        return "set" + name.replaceFirstChar { it.uppercaseChar() }
    }

    private fun SkeletonClass.isInterface(): Boolean {
        return (access and Opcodes.ACC_INTERFACE) != 0
    }

    private fun writeJar(classes: Map<String, SkeletonClass>, outputJar: Path) {
        val parent = outputJar.toAbsolutePath().parent
        if (parent != null) Files.createDirectories(parent)
        val temp = Files.createTempFile(parent ?: Path.of("."), outputJar.fileName.toString(), ".tmp")
        try {
            JarOutputStream(Files.newOutputStream(temp)).use { out ->
                for (internalName in classes.keys.sorted()) {
                    val skeleton = classes.getValue(internalName)
                    out.putNextEntry(JarEntry("$internalName.class"))
                    out.write(renderClass(skeleton))
                    out.closeEntry()
                }
            }
            Files.move(temp, outputJar, StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            Files.deleteIfExists(temp)
            throw t
        }
    }

    private fun renderClass(skeleton: SkeletonClass): ByteArray {
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        writer.visit(
            Opcodes.V1_8,
            skeleton.access,
            skeleton.internalName,
            skeleton.signature,
            skeleton.superName,
            skeleton.interfaces.toTypedArray(),
        )
        for (entry in skeleton.innerClasses) {
            writer.visitInnerClass(entry.name, entry.outerName, entry.innerName, entry.access)
        }
        for (field in skeleton.fields) {
            val fv = writer.visitField(
                field.access,
                field.name,
                field.descriptor,
                field.signature,
                null,
            )
            field.nullable?.let { nullable ->
                if (!isPrimitiveDescriptor(field.descriptor)) {
                    fv.visitAnnotation(annotationDescriptor(nullable), false)?.visitEnd()
                }
            }
            fv.visitEnd()
        }
        for (method in skeleton.methods) {
            val mv = writer.visitMethod(
                method.access,
                method.name,
                method.descriptor,
                method.signature,
                null,
            )
            val isAbstract = (method.access and Opcodes.ACC_ABSTRACT) != 0
            if (!isAbstract) {
                mv.visitCode()
                if (method.isConstructor) {
                    mv.visitVarInsn(Opcodes.ALOAD, 0)
                    mv.visitMethodInsn(
                        Opcodes.INVOKESPECIAL,
                        skeleton.superName,
                        "<init>",
                        "()V",
                        false,
                    )
                    mv.visitInsn(Opcodes.RETURN)
                    mv.visitMaxs(0, 0)
                } else {
                    mv.visitTypeInsn(Opcodes.NEW, "java/lang/UnsupportedOperationException")
                    mv.visitInsn(Opcodes.DUP)
                    mv.visitMethodInsn(
                        Opcodes.INVOKESPECIAL,
                        "java/lang/UnsupportedOperationException",
                        "<init>",
                        "()V",
                        false,
                    )
                    mv.visitInsn(Opcodes.ATHROW)
                    mv.visitMaxs(0, 0)
                }
            }
            method.returnNullable?.let { nullable ->
                val returnType = Type.getReturnType(method.descriptor)
                if (returnType.sort !in PRIMITIVE_SORTS) {
                    mv.visitAnnotation(annotationDescriptor(nullable), false)?.visitEnd()
                }
            }
            method.annotableParameterCount?.let { count ->
                mv.visitAnnotableParameterCount(count, false)
            }
            method.parameters.forEachIndexed { index, parameter ->
                parameter.nullable?.let { nullable ->
                    if (Type.getType(parameter.descriptor).sort !in PRIMITIVE_SORTS) {
                        mv.visitParameterAnnotation(index, annotationDescriptor(nullable), false)?.visitEnd()
                    }
                }
            }
            mv.visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun annotationDescriptor(nullable: Boolean): String {
        return if (nullable) JETBRAINS_NULLABLE else JETBRAINS_NONNULL
    }

    private fun isPrimitiveDescriptor(descriptor: String): Boolean {
        return Type.getType(descriptor).sort in PRIMITIVE_SORTS
    }

    private data class ParamSpec(
        val descriptor: String,
        val signature: String,
        val nullable: Boolean?,
        val name: String,
        val hasDefault: Boolean,
    )

    private data class InnerClassEntry(
        val name: String,
        val outerName: String?,
        val innerName: String?,
        val access: Int,
    )

    private data class SkeletonClass(
        val internalName: String,
        val access: Int,
        val superName: String,
        val interfaces: Set<String> = emptySet(),
        val signature: String? = null,
        val methods: MutableList<SkeletonMethod> = ArrayList(),
        val fields: MutableList<SkeletonField> = ArrayList(),
        val innerClasses: MutableList<InnerClassEntry> = ArrayList(),
        var enclosingInternalName: String? = null,
        var innerSimpleName: String? = null,
        var innerAccess: Int = 0,
    ) {
        fun addMethod(method: SkeletonMethod) {
            if (methods.none { it.name == method.name && it.descriptor == method.descriptor }) {
                methods += method
            }
        }

        fun addField(field: SkeletonField) {
            if (fields.none { it.name == field.name }) {
                fields += field
            }
        }

        fun addInnerClass(entry: InnerClassEntry) {
            if (innerClasses.none {
                    it.name == entry.name && it.outerName == entry.outerName && it.innerName == entry.innerName
                }
            ) {
                innerClasses += entry
            }
        }
    }

    private data class SkeletonMethod(
        val access: Int,
        val name: String,
        val descriptor: String,
        val returnNullable: Boolean? = null,
        val parameters: List<SkeletonParam> = emptyList(),
        val isConstructor: Boolean = false,
        val signature: String? = null,
        val annotableParameterCount: Int? = null,
        val origin: CallableOrigin? = null,
    )

    private data class SkeletonParam(
        val descriptor: String,
        val nullable: Boolean?,
        val name: String = "",
    )

    private data class SkeletonField(
        val access: Int,
        val name: String,
        val descriptor: String,
        val nullable: Boolean?,
        val signature: String? = null,
    )

    private val PRIMITIVE_SORTS = setOf(
        Type.BOOLEAN,
        Type.BYTE,
        Type.SHORT,
        Type.INT,
        Type.LONG,
        Type.FLOAT,
        Type.DOUBLE,
        Type.CHAR,
        Type.VOID,
    )
}
