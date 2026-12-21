package com.github.tnoalex.runner

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.TypePath
import org.objectweb.asm.TypeReference
import org.objectweb.asm.signature.SignatureReader
import org.objectweb.asm.signature.SignatureVisitor
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.net.URLClassLoader
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.zip.ZipFile

/**
 * Converts NullAway's curated library models into an XAP nullability snapshot.
 *
 * Four sources are supported:
 *
 * - the bundled JSpecify JDK models resource (`jspecify-jdk.astubx`) shipped by
 *   `com.uber.nullaway:nullaway`;
 * - `LibraryModelsHandler.DefaultLibraryModels`;
 * - declaration and top-level type-use nullability annotations in Android SDK
 *   stub JARs (`android.annotation.Nullable` / `NonNull` and `Recently*`
 *   variants);
 * - a small exact-subject table for proven hot APIs that are unannotated in
 *   those SDK/JDK artifacts.
 *
 * Only direct nullability facts are emitted. Flow-sensitive behavioral
 * contracts (`failIfNullParameters`, `nullImplies*`, `castToNonNullMethods`,
 * `PolyNullLocation`, stream models) and nested type-use annotations are not
 * converted into static facts. Missing or unsupported signatures are skipped
 * so XLint keeps its `UNKNOWN` / platform-type fallback.
 */
object NullAwayLibraryModelsConverter {
    private const val JSPECIFY_JDK_RESOURCE = "jspecify-jdk.astubx"
    private const val CURATED_MODELS_RESOURCE =
        "com/github/tnoalex/runner/curated-library-models.tsv"
    private const val VERSION_1_FILE_MAGIC_NUMBER = 481874642
    private const val VERSION_2_FILE_MAGIC_NUMBER = 481874643

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty()) {
            usageAndExit()
        }
        val output = File(args[0])
        var includeJSpecifyJdk = true
        var includeDefaultLibraryModels = true
        var includeCuratedModels = true
        var jdkAstubxFile: File? = null
        var curatedModelsFile: File? = null
        var lookupClasspath: List<File> = emptyList()
        var index = 1
        while (index < args.size) {
            when (args[index]) {
                "--jspecify-jdk-astubx" -> {
                    index++
                    if (index >= args.size) {
                        System.err.println("--jspecify-jdk-astubx requires a file path")
                        kotlin.system.exitProcess(2)
                    }
                    jdkAstubxFile = File(args[index])
                }
                "--lookup-classpath" -> {
                    index++
                    if (index >= args.size) {
                        System.err.println("--lookup-classpath requires a path")
                        kotlin.system.exitProcess(2)
                    }
                    lookupClasspath = args[index]
                        .split(File.pathSeparatorChar)
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .map(::File)
                }
                "--skip-jspecify-jdk" -> includeJSpecifyJdk = false
                "--skip-default-library-models" -> includeDefaultLibraryModels = false
                "--skip-curated-models" -> includeCuratedModels = false
                "--curated-models" -> {
                    index++
                    if (index >= args.size) {
                        System.err.println("--curated-models requires a file path")
                        kotlin.system.exitProcess(2)
                    }
                    curatedModelsFile = File(args[index])
                }
                else -> {
                    System.err.println("unknown argument: ${args[index]}")
                    usageAndExit()
                }
            }
            index++
        }
        if (jdkAstubxFile != null && !includeJSpecifyJdk) {
            System.err.println("--jspecify-jdk-astubx conflicts with --skip-jspecify-jdk")
            kotlin.system.exitProcess(2)
        }
        if (jdkAstubxFile != null && !jdkAstubxFile.isFile) {
            System.err.println("--jspecify-jdk-astubx file does not exist: ${jdkAstubxFile.absolutePath}")
            kotlin.system.exitProcess(2)
        }
        if (curatedModelsFile != null && !includeCuratedModels) {
            System.err.println("--curated-models conflicts with --skip-curated-models")
            kotlin.system.exitProcess(2)
        }
        if (curatedModelsFile != null && !curatedModelsFile.isFile) {
            System.err.println("--curated-models file does not exist: ${curatedModelsFile.absolutePath}")
            kotlin.system.exitProcess(2)
        }
        val lookupLoader = if (lookupClasspath.isEmpty()) {
            null
        } else {
            URLClassLoader(
                lookupClasspath.map { it.toURI().toURL() }.toTypedArray(),
                ClassLoader.getPlatformClassLoader(),
            )
        }
        val lookupFiles = lookupClasspath.filter { it.isFile }.sortedBy { it.absolutePath }
        val androidJars = lookupFiles.filter { it.name == "android.jar" }
        try {
            val result = convert(
                includeJSpecifyJdk = includeJSpecifyJdk,
                includeDefaultLibraryModels = includeDefaultLibraryModels,
                jdkAstubx = jdkAstubxFile?.inputStream(),
                classLoader = lookupLoader ?: preferredClassLoader(),
                androidJars = androidJars,
                includeCuratedModels = includeCuratedModels,
                curatedModels = curatedModelsFile?.inputStream(),
            )
            output.parentFile?.mkdirs()
            writeStubJar(result, output, lookupLoader ?: preferredClassLoader())
            val originCounts = result.facts
                .groupingBy { it.origin.name.lowercase() }
                .eachCount()
                .toSortedMap()
                .entries
                .joinToString(", ") { "${it.key}=${it.value}" }
            println(
                "XLint NullAway library stub: ${result.facts.size} facts " +
                    "(JSpecify JDK=${result.jspecifyJdkFacts}, " +
                    "DefaultLibraryModels=${result.defaultLibraryModelsFacts}, " +
                    "Android=${result.androidFacts}, Curated=${result.curatedFacts}; " +
                    "origins=$originCounts) " +
                    "-> ${output.absolutePath}"
            )
        } finally {
            lookupLoader?.close()
        }
    }

    private fun writeStubJar(
        result: CombinedConversionResult,
        output: File,
        classLoader: ClassLoader,
    ) {
        val index = ClasspathIndex(classLoader)
        val classes = sortedMapOf<String, ByteArray>()
        for (fact in result.facts) {
            val owner = fact.owner.trim().removeSurrounding("L", ";").replace('.', '/')
            if (owner !in classes) {
                index.readClassBytes(owner)?.let { classes[owner] = it }
            }
        }
        val temp = File(output.parentFile, "${output.name}.tmp")
        val built = NullabilityOverlayBuilder.buildStubJar(
            classes,
            result.facts,
            temp.toPath(),
            StubOrigin.LIBRARY_MODEL,
        )
        try {
            Files.move(
                temp.toPath(),
                output.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            Files.deleteIfExists(temp.toPath())
            throw t
        }
        println(
            "XLint NullAway library stub jar: ${built.classCount} classes, " +
                "${built.annotationsWritten} annotations -> ${output.absolutePath}"
        )
    }

    private fun usageAndExit(): Nothing {
        System.err.println(
            "usage: NullAwayLibraryModelsConverter <output-stub.jar> " +
                "[--jspecify-jdk-astubx <file>] [--lookup-classpath <path>] " +
                "[--skip-jspecify-jdk] [--skip-default-library-models] " +
                "[--curated-models <file>] [--skip-curated-models]"
        )
        kotlin.system.exitProcess(2)
    }

    /** Result of converting all requested library model sources. */
    data class CombinedConversionResult(
        val facts: List<Fact>,
        val jspecifyJdkFacts: Int,
        val defaultLibraryModelsFacts: Int,
        val androidFacts: Int = 0,
        val curatedFacts: Int = 0,
    )

    fun convert(
        includeJSpecifyJdk: Boolean = true,
        includeDefaultLibraryModels: Boolean = true,
        jdkAstubx: InputStream? = null,
        classLoader: ClassLoader = preferredClassLoader(),
        androidJars: List<File> = emptyList(),
        includeCuratedModels: Boolean = true,
        curatedModels: InputStream? = null,
    ): CombinedConversionResult {
        val index = ClasspathIndex(classLoader)
        val jdkFacts = FactCollector(FactOrigin.HARDCODED_MODEL)
        if (includeJSpecifyJdk) {
            val stream = jdkAstubx ?: openBundledJSpecifyJdkModels(classLoader)
            if (stream == null) {
                error(
                    "bundled $JSPECIFY_JDK_RESOURCE not found on the converter classpath; " +
                        "add com.uber.nullaway:nullaway or pass --jspecify-jdk-astubx"
                )
            }
            stream.use { convertAstubx(it, index, jdkFacts) }
        }
        val modelFacts = FactCollector(FactOrigin.HARDCODED_MODEL)
        if (includeDefaultLibraryModels) {
            convertDefaultLibraryModels(index, modelFacts)
        }
        val androidFacts = FactCollector(FactOrigin.ORIGINAL_ANNOTATION)
        for (androidJar in androidJars) {
            convertAndroidAnnotations(androidJar, androidFacts)
        }
        val curatedFacts = FactCollector(FactOrigin.HARDCODED_MODEL)
        if (includeCuratedModels) {
            convertCuratedModels(curatedFacts, curatedModels, classLoader)
        }
        val merged = FactCollector()
        jdkFacts.all().forEach(merged::record)
        modelFacts.all().forEach(merged::record)
        androidFacts.all().forEach(merged::record)
        curatedFacts.all().forEach(merged::record)
        val finalFacts = filterFactsRespectingOriginal(index, merged.sortedFacts())
        return CombinedConversionResult(
            facts = finalFacts,
            jspecifyJdkFacts = jdkFacts.size,
            defaultLibraryModelsFacts = modelFacts.size,
            androidFacts = androidFacts.size,
            curatedFacts = curatedFacts.size,
        )
    }

    fun convertJSpecifyJdk(
        astubx: InputStream,
        classLoader: ClassLoader = preferredClassLoader(),
    ): ConversionResult {
        val index = ClasspathIndex(classLoader)
        val facts = FactCollector(FactOrigin.HARDCODED_MODEL)
        convertAstubx(astubx, index, facts)
        val finalFacts = filterFactsRespectingOriginal(index, facts.sortedFacts())
        return ConversionResult(finalFacts.size, finalFacts)
    }

    fun convertDefaultLibraryModels(
        classLoader: ClassLoader = preferredClassLoader(),
    ): ConversionResult {
        val index = ClasspathIndex(classLoader)
        val facts = FactCollector(FactOrigin.HARDCODED_MODEL)
        convertDefaultLibraryModels(index, facts)
        val finalFacts = filterFactsRespectingOriginal(index, facts.sortedFacts())
        return ConversionResult(finalFacts.size, finalFacts)
    }

    /**
     * Explicit annotations already present in the original classfile always win.
     * Model sources must not turn an original @Nullable into a conflicting
     * @NonNull fact (or vice versa).
     */
    private fun filterFactsRespectingOriginal(
        index: ClasspathIndex,
        facts: List<Fact>,
    ): List<Fact> = facts.filterNot { fact ->
        index.originalAnnotations(fact).any { it.value != fact.value }
    }

    private fun openBundledJSpecifyJdkModels(classLoader: ClassLoader): InputStream? {
        return classLoader.getResourceAsStream(JSPECIFY_JDK_RESOURCE)
            ?: NullAwayLibraryModelsConverter::class.java.classLoader
                ?.getResourceAsStream(JSPECIFY_JDK_RESOURCE)
            ?: ClassLoader.getSystemResourceAsStream(JSPECIFY_JDK_RESOURCE)
    }

    private fun preferredClassLoader(): ClassLoader =
        Thread.currentThread().contextClassLoader
            ?: NullAwayLibraryModelsConverter::class.java.classLoader
            ?: ClassLoader.getSystemClassLoader()

    // ---------------------------------------------------------------------
    // JSpecify JDK astubx
    // ---------------------------------------------------------------------

    private fun convertAstubx(
        stream: InputStream,
        index: ClasspathIndex,
        facts: FactCollector,
    ) {
        val input = DataInputStream(stream.buffered())
        val magic = input.readInt()
        if (magic != VERSION_1_FILE_MAGIC_NUMBER && magic != VERSION_2_FILE_MAGIC_NUMBER) {
            error("invalid stubx magic number: $magic")
        }
        val strings = Array(input.readInt()) { input.readUTF() }

        repeat(input.readInt()) {
            input.readInt()
            input.readInt()
        }
        repeat(input.readInt()) {
            input.readInt()
            input.readInt()
        }

        repeat(input.readInt()) {
            val signature = strings[input.readInt()]
            val annotation = strings[input.readInt()]
            val value = classifyAnnotation(annotation)
            if (value != null) {
                addAstubxMethodFact(signature, -1, value, index, facts)
            }
        }
        val methodUpperBounds = ArrayList<Pair<String, Int>>()
        repeat(input.readInt()) {
            val signature = strings[input.readInt()]
            val typeVariableIndex = input.readInt()
            methodUpperBounds.add(signature to typeVariableIndex)
        }
        repeat(input.readInt()) {
            val signature = strings[input.readInt()]
            val parameterIndex = input.readInt()
            val annotation = strings[input.readInt()]
            val value = classifyAnnotation(annotation)
            if (value != null) {
                addAstubxMethodFact(signature, parameterIndex, value, index, facts)
            }
        }
        // Nested type-use annotations are not top-level facts supported by XAP.
        repeat(input.readInt()) {
            input.readInt()
            input.readInt()
            input.readInt()
            repeat(input.readInt()) {
                input.readInt()
                input.readInt()
            }
        }
        val nullMarkedClasses = Array(input.readInt()) { strings[input.readInt()] }
        val classUpperBounds = LinkedHashMap<String, MutableSet<Int>>()
        repeat(input.readInt()) {
            repeat(input.readInt()) {
                val className = strings[input.readInt()]
                val typeVariableIndex = input.readInt()
                classUpperBounds.getOrPut(className) { LinkedHashSet() }.add(typeVariableIndex)
            }
        }
        if (magic == VERSION_2_FILE_MAGIC_NUMBER) {
            repeat(input.readInt()) {
                val className = strings[input.readInt()]
                repeat(input.readInt()) {
                    val fieldName = strings[input.readInt()]
                    addNullableFieldFact(className, fieldName, index, facts)
                }
            }
        }
        expandNullMarkedClasses(nullMarkedClasses, methodUpperBounds, classUpperBounds, index, facts)
    }

    /**
     * JSpecify `NullMarked` classes make unannotated top-level reference
     * returns, parameters, and fields non-null. Explicit nullable facts were
     * recorded first and win in [FactCollector.record], so this only fills
     * declarations that the model does not mark nullable.
     */
    private fun expandNullMarkedClasses(
        classNames: Array<String>,
        methodUpperBounds: List<Pair<String, Int>>,
        classUpperBounds: Map<String, Set<Int>>,
        index: ClasspathIndex,
        facts: FactCollector,
    ) {
        val nullableMethodTypeVariables = resolveMethodNullableTypeVariables(methodUpperBounds, index)
        val nullableClassTypeVariables = resolveClassNullableTypeVariables(classUpperBounds, index)
        for (className in classNames) {
            val owner = index.resolveClass(className) ?: continue
            val classTypeVariables = nullableClassTypeVariables[owner].orEmpty()
            for (method in index.methods(owner)) {
                if (method.name == "<clinit>" || method.name == "<init>" || method.isSynthetic) continue
                val close = method.descriptor.indexOf(')')
                if (close < 0) continue
                val nullableTypeVariables =
                    classTypeVariables + nullableMethodTypeVariables[owner to method.descriptor].orEmpty()
                val topLevelTypeVariables = methodTopLevelTypeVariables(method.signature)
                val returnDescriptor = method.descriptor.substringAfter(')')
                if (isReferenceDescriptor(returnDescriptor) &&
                    topLevelTypeVariables[-1] !in nullableTypeVariables
                ) {
                    facts.record(
                        methodFact(owner, method.name, method.descriptor, "return", null, "nonNull")
                    )
                }
                val parameters = method.parameterDescriptors()
                for ((position, descriptor) in parameters.withIndex()) {
                    if (isReferenceDescriptor(descriptor) &&
                        topLevelTypeVariables[position] !in nullableTypeVariables
                    ) {
                        facts.record(
                            methodFact(owner, method.name, method.descriptor, "parameter", position, "nonNull")
                        )
                    }
                }
            }
            for ((fieldName, field) in index.fields(owner)) {
                if (!isReferenceDescriptor(field.descriptor)) continue
                val fieldTypeVariable = typeTopLevelVariable(field.signature)
                if (fieldTypeVariable != null && fieldTypeVariable in classTypeVariables) continue
                facts.record(
                    Fact(owner, fieldName, field.descriptor, "field", "field", null, "nonNull")
                )
            }
        }
    }

    private fun resolveMethodNullableTypeVariables(
        methodUpperBounds: List<Pair<String, Int>>,
        index: ClasspathIndex,
    ): Map<Pair<String, String>, Set<String>> {
        val result = LinkedHashMap<Pair<String, String>, MutableSet<String>>()
        for ((signature, typeVariableIndex) in methodUpperBounds) {
            val colon = signature.indexOf(':')
            if (colon <= 0) continue
            val owner = index.resolveClass(signature.substring(0, colon)) ?: continue
            val parsed = parseFullMethodSignature(signature.substring(colon + 1)) ?: continue
            val descriptor = resolveAstubxMethodDescriptor(owner, parsed, index) ?: continue
            val name = parsed.typeVariables.toList().getOrNull(typeVariableIndex) ?: continue
            result.getOrPut(owner to descriptor) { LinkedHashSet() }.add(name)
        }
        return result
    }

    private fun resolveClassNullableTypeVariables(
        classUpperBounds: Map<String, Set<Int>>,
        index: ClasspathIndex,
    ): Map<String, Set<String>> {
        val result = LinkedHashMap<String, MutableSet<String>>()
        for ((className, positions) in classUpperBounds) {
            val owner = index.resolveClass(className) ?: continue
            val names = index.classTypeParameterNames(owner)
            for (position in positions) {
                val name = names.getOrNull(position) ?: continue
                result.getOrPut(owner) { LinkedHashSet() }.add(name)
            }
        }
        return result
    }

    private fun methodTopLevelTypeVariables(signature: String?): Map<Int, String> {
        if (signature == null) return emptyMap()
        val result = HashMap<Int, String>()
        var currentSlot: Int? = null
        var nextParameter = 0
        SignatureReader(signature).accept(
            object : SignatureVisitor(Opcodes.ASM9) {
                override fun visitFormalTypeParameter(name: String) {}

                override fun visitClassBound(): SignatureVisitor = ignoreSignatureVisitor()

                override fun visitInterfaceBound(): SignatureVisitor = ignoreSignatureVisitor()

                override fun visitParameterType(): SignatureVisitor {
                    currentSlot = nextParameter++
                    return this
                }

                override fun visitReturnType(): SignatureVisitor {
                    currentSlot = -1
                    return this
                }

                override fun visitTypeVariable(name: String) {
                    currentSlot?.let { result[it] = name }
                    currentSlot = null
                }

                override fun visitClassType(name: String) {
                    currentSlot = null
                }

                override fun visitBaseType(descriptor: Char) {
                    currentSlot = null
                }

                override fun visitArrayType(): SignatureVisitor {
                    currentSlot = null
                    return ignoreSignatureVisitor()
                }

                override fun visitTypeArgument(wildcard: Char): SignatureVisitor =
                    ignoreSignatureVisitor()
            }
        )
        return result
    }

    private fun typeTopLevelVariable(signature: String?): String? {
        if (signature == null) return null
        var result: String? = null
        SignatureReader(signature).acceptType(
            object : SignatureVisitor(Opcodes.ASM9) {
                override fun visitTypeVariable(name: String) {
                    result = name
                }

                override fun visitClassType(name: String) {
                    result = null
                }

                override fun visitBaseType(descriptor: Char) {
                    result = null
                }

                override fun visitArrayType(): SignatureVisitor {
                    result = null
                    return ignoreSignatureVisitor()
                }

                override fun visitTypeArgument(wildcard: Char): SignatureVisitor =
                    ignoreSignatureVisitor()
            }
        )
        return result
    }

    private fun ignoreSignatureVisitor(): SignatureVisitor =
        object : SignatureVisitor(Opcodes.ASM9) {}

    private fun addAstubxMethodFact(
        signature: String,
        parameterIndex: Int,
        value: String,
        index: ClasspathIndex,
        facts: FactCollector,
    ) {
        val colon = signature.indexOf(':')
        if (colon <= 0) return
        val ownerName = signature.substring(0, colon)
        val methodPart = signature.substring(colon + 1)
        val owner = index.resolveClass(ownerName) ?: return
        val parsed = parseFullMethodSignature(methodPart)
            ?: parseDefaultMethodSignature(methodPart)?.takeIf {
                resolveAstubxMethodName(owner, it.name) == "<init>"
            }
            ?: return
        val methodName = resolveAstubxMethodName(owner, parsed.name)
        val descriptor = resolveAstubxMethodDescriptor(owner, parsed, index, methodName) ?: return
        if (parameterIndex < 0) {
            if (!isReferenceDescriptor(descriptor.substringAfter(')'))) return
            facts.record(methodFact(owner, methodName, descriptor, "return", null, value))
            return
        }
        val parameterDescriptors = parsed.parameterTypes.map {
            descriptorFor(it, parsed.typeVariables, index) ?: return
        }
        if (parameterIndex >= parameterCount(descriptor)) return
        val parameterDescriptor = parameterDescriptors.getOrNull(parameterIndex) ?: return
        if (!isReferenceDescriptor(parameterDescriptor)) return
        facts.record(methodFact(owner, methodName, descriptor, "parameter", parameterIndex, value))
    }

    private fun resolveAstubxMethodDescriptor(
        owner: String,
        parsed: ParsedMethod,
        index: ClasspathIndex,
        methodName: String = resolveAstubxMethodName(owner, parsed.name),
    ): String? {
        val parameterDescriptors = parsed.parameterTypes.map {
            descriptorFor(it, parsed.typeVariables, index) ?: return null
        }
        val expectedParameters = parameterDescriptors.joinToString("")
        val candidates = index.methods(owner).filter { method ->
            method.name == methodName &&
                method.descriptor.substring(1, method.descriptor.indexOf(')')) == expectedParameters
        }
        if (candidates.isEmpty()) return null
        val nonBridge = candidates.filter { !it.isBridge }
        val pool = nonBridge.ifEmpty { candidates }
        if (pool.size == 1) return pool[0].descriptor
        val computedReturn = descriptorFor(parsed.returnType, parsed.typeVariables, index)
        return pool.firstOrNull { it.descriptor.substringAfter(')') == computedReturn }?.descriptor
            ?: pool.firstOrNull()?.descriptor
    }

    private fun resolveAstubxMethodName(owner: String, parsedName: String): String {
        if (parsedName == "<init>") return "<init>"
        val ownerLast = owner.substringAfterLast('/')
        val ownerSimple = ownerLast.substringAfterLast('$')
        val ownerDotted = ownerLast.replace('$', '.')
        return if (parsedName == ownerLast || parsedName == ownerSimple || parsedName == ownerDotted) {
            "<init>"
        } else {
            parsedName
        }
    }

    private fun addNullableFieldFact(
        ownerName: String,
        fieldName: String,
        index: ClasspathIndex,
        facts: FactCollector,
    ) {
        val owner = index.resolveClass(ownerName) ?: return
        val descriptor = index.fieldDescriptor(owner, fieldName) ?: return
        if (!isReferenceDescriptor(descriptor)) return
        facts.record(
            Fact(
                owner,
                fieldName,
                descriptor,
                "field",
                "field",
                null,
                "nullable",
            )
        )
    }

    // ---------------------------------------------------------------------
    // DefaultLibraryModels
    // ---------------------------------------------------------------------

    /**
     * Converts only the explicit fixed nullability sets from DefaultLibraryModels.
     * Class-level `nullMarkedClasses` and nullable type-variable upper bounds are
     * intentionally not expanded here: they are conditional/partial models and
     * would require the same type-variable-aware expansion as the JSpecify JDK
     * astubx. Uncovered declarations stay UNKNOWN.
     */
    private fun convertDefaultLibraryModels(
        index: ClasspathIndex,
        facts: FactCollector,
    ) {
        val models = loadDefaultLibraryModels() ?: return
        for (methodRef in models.nullableReturns) {
            addModelMethodFact(methodRef, -1, "nullable", index, facts)
        }
        for (methodRef in models.nonNullReturns) {
            addModelMethodFact(methodRef, -1, "nonNull", index, facts)
        }
        for ((methodRef, parameterIndex) in models.explicitlyNullableParameters) {
            addModelMethodFact(methodRef, parameterIndex, "nullable", index, facts)
        }
        for ((methodRef, parameterIndex) in models.nonNullParameters) {
            addModelMethodFact(methodRef, parameterIndex, "nonNull", index, facts)
        }
        for (fieldRef in models.nullableFields) {
            val owner = index.resolveClass(fieldRef.owner) ?: continue
            val descriptor = index.fieldDescriptor(owner, fieldRef.name) ?: continue
            if (!isReferenceDescriptor(descriptor)) continue
            facts.record(
                Fact(owner, fieldRef.name, descriptor, "field", "field", null, "nullable")
            )
        }
    }

    // ---------------------------------------------------------------------
    // Android SDK declaration annotations and curated hot APIs
    // ---------------------------------------------------------------------

    /**
     * Android SDK stubs carry declaration or type-use annotations such as
     * `android.annotation.Nullable` / `NonNull` (and AndroidX `Recently*`
     * aliases) even though the Gradle dependency source analyzer never sees
     * `android.jar`. Emit those direct facts so the backend can resolve common
     * framework methods instead of leaving them as platform types.
     */
    private fun convertAndroidAnnotations(jar: File, facts: FactCollector) {
        if (!jar.isFile) return
        try {
            ZipFile(jar).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.endsWith(".class")) continue
                    if (entry.name == "module-info.class" || entry.name.endsWith("/module-info.class")) continue
                    val bytes = try {
                        zip.getInputStream(entry).use { it.readBytes() }
                    } catch (_: Throwable) {
                        continue
                    }
                    try {
                        ClassReader(bytes).accept(
                            AndroidAnnotationVisitor(facts),
                            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
                        )
                    } catch (_: Throwable) {
                        // Malformed or unsupported class files must not abort
                        // model generation for the rest of the SDK jar.
                    }
                }
            }
        } catch (_: Throwable) {
            // A missing/corrupt SDK jar keeps the existing UNKNOWN fallback.
        }
    }

    private class AndroidAnnotationVisitor(
        private val facts: FactCollector,
    ) : ClassVisitor(Opcodes.ASM9) {
        private var owner: String? = null

        override fun visit(
            version: Int,
            access: Int,
            name: String,
            signature: String?,
            superName: String?,
            interfaces: Array<out String>?,
        ) {
            owner = name
        }

        override fun visitField(
            access: Int,
            name: String,
            descriptor: String,
            signature: String?,
            value: Any?,
        ): FieldVisitor? {
            val currentOwner = owner ?: return null
            if (access and Opcodes.ACC_SYNTHETIC != 0) return null
            if (!isReferenceDescriptor(descriptor)) return null
            return object : FieldVisitor(Opcodes.ASM9) {
                private var annotationValue: String? = null

                override fun visitAnnotation(descriptor: String, visible: Boolean): org.objectweb.asm.AnnotationVisitor? {
                    annotationValue = mergeAnnotationValue(annotationValue, classifyAnnotation(descriptor))
                    return null
                }

                override fun visitTypeAnnotation(
                    typeRef: Int,
                    typePath: TypePath?,
                    descriptor: String,
                    visible: Boolean,
                ): org.objectweb.asm.AnnotationVisitor? {
                    if (typePath == null && TypeReference(typeRef).sort == TypeReference.FIELD) {
                        annotationValue = mergeAnnotationValue(annotationValue, classifyAnnotation(descriptor))
                    }
                    return null
                }

                override fun visitEnd() {
                    val resolved = annotationValue ?: return
                    facts.record(
                        Fact(
                            currentOwner,
                            name,
                            descriptor,
                            "field",
                            "field",
                            null,
                            resolved,
                        )
                    )
                }
            }
        }

        override fun visitMethod(
            access: Int,
            name: String,
            descriptor: String,
            signature: String?,
            exceptions: Array<out String>?,
        ): MethodVisitor? {
            val currentOwner = owner ?: return null
            if (name == "<clinit>") return null
            if (access and (Opcodes.ACC_SYNTHETIC or Opcodes.ACC_BRIDGE) != 0) return null
            val parameterDescriptors = methodParameterDescriptors(descriptor)
            return object : MethodVisitor(Opcodes.ASM9) {
                private var returnValue: String? = null
                private val parameterValues = HashMap<Int, String>()

                override fun visitAnnotation(descriptor: String, visible: Boolean): org.objectweb.asm.AnnotationVisitor? {
                    returnValue = mergeAnnotationValue(returnValue, classifyAnnotation(descriptor))
                    return null
                }

                override fun visitParameterAnnotation(
                    parameter: Int,
                    descriptor: String,
                    visible: Boolean,
                ): org.objectweb.asm.AnnotationVisitor? {
                    if (parameter in parameterDescriptors.indices) {
                        parameterValues[parameter] = mergeAnnotationValue(
                            parameterValues[parameter],
                            classifyAnnotation(descriptor),
                        ) ?: return null
                    }
                    return null
                }

                override fun visitTypeAnnotation(
                    typeRef: Int,
                    typePath: TypePath?,
                    descriptor: String,
                    visible: Boolean,
                ): org.objectweb.asm.AnnotationVisitor? {
                    if (typePath != null) return null
                    when (TypeReference(typeRef).sort) {
                        TypeReference.METHOD_RETURN -> {
                            returnValue = mergeAnnotationValue(
                                returnValue,
                                classifyAnnotation(descriptor),
                            )
                        }
                        TypeReference.METHOD_FORMAL_PARAMETER -> {
                            val parameter = TypeReference(typeRef).formalParameterIndex
                            if (parameter in parameterDescriptors.indices) {
                                parameterValues[parameter] = mergeAnnotationValue(
                                    parameterValues[parameter],
                                    classifyAnnotation(descriptor),
                                ) ?: return null
                            }
                        }
                    }
                    return null
                }

                override fun visitEnd() {
                    val close = descriptor.indexOf(')')
                    if (close < 0) return
                    val returnDescriptor = descriptor.substring(close + 1)
                    val resolvedReturn = returnValue
                    if (resolvedReturn != null && isReferenceDescriptor(returnDescriptor)) {
                        facts.record(
                            methodFact(currentOwner, name, descriptor, "return", null, resolvedReturn)
                        )
                    }
                    for ((index, value) in parameterValues) {
                        val parameterDescriptor = parameterDescriptors.getOrNull(index) ?: continue
                        if (!isReferenceDescriptor(parameterDescriptor)) continue
                        facts.record(
                            methodFact(currentOwner, name, descriptor, "parameter", index, value)
                        )
                    }
                }
            }
        }
    }

    private fun mergeAnnotationValue(current: String?, incoming: String?): String? {
        if (incoming == null) return current
        if (current == "nullable" || incoming == "nullable") return "nullable"
        return incoming
    }

    private fun methodParameterDescriptors(descriptor: String): List<String> {
        val close = descriptor.indexOf(')')
        if (close < 0) return emptyList()
        val result = ArrayList<String>()
        var index = 1
        while (index < close) {
            val start = index
            while (index < descriptor.length && descriptor[index] == '[') index++
            if (index >= descriptor.length) return emptyList()
            if (descriptor[index] == 'L') {
                val end = descriptor.indexOf(';', index)
                if (end < 0) return emptyList()
                index = end + 1
            } else {
                index++
            }
            result.add(descriptor.substring(start, index))
        }
        return result
    }

    /**
     * Loads exact-subject models from the bundled/editable TSV resource (or
     * the caller-provided file) instead of embedding facts in production code.
     */
    private fun convertCuratedModels(
        facts: FactCollector,
        curatedModels: InputStream?,
        classLoader: ClassLoader,
    ) {
        val stream = curatedModels
            ?: classLoader.getResourceAsStream(CURATED_MODELS_RESOURCE)
            ?: object {}.javaClass.classLoader.getResourceAsStream(CURATED_MODELS_RESOURCE)
            ?: error("bundled $CURATED_MODELS_RESOURCE not found on the converter classpath")
        stream.bufferedReader().use { reader ->
            reader.lineSequence().forEachIndexed { index, raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val parts = line.split('\t')
                if (parts.size != 7) {
                    error("invalid curated model line ${index + 1}: expected 7 tab-separated fields")
                }
                val parameterIndex = parts[5].takeIf { it != "-" }?.toIntOrNull()
                    ?: if (parts[5] == "-") null else error("invalid parameter index on curated model line ${index + 1}")
                facts.record(
                    Fact(
                        owner = parts[0],
                        name = parts[1],
                        descriptor = parts[2],
                        subjectKind = parts[3],
                        elementKind = parts[4],
                        parameterIndex = parameterIndex,
                        value = parts[6],
                    )
                )
            }
        }
    }

    private fun addModelMethodFact(
        methodRef: RawMethodRef,
        parameterIndex: Int,
        value: String,
        index: ClasspathIndex,
        facts: FactCollector,
    ) {
        val owner = index.resolveClass(methodRef.owner) ?: return
        val parsed = parseDefaultMethodSignature(methodRef.fullMethodSig) ?: return
        val parameterDescriptors = parsed.parameterTypes.map { type ->
            descriptorFor(type, parsed.typeVariables, index) ?: return
        }
        val candidates = index.methods(owner).filter { method ->
            method.name == methodRef.name &&
                parameterDescriptors.size == parameterCount(method.descriptor) &&
                method.descriptor.substring(1, method.descriptor.indexOf(')')) ==
                parameterDescriptors.joinToString("")
        }
        val resolved = candidates.filter { !it.isBridge }.singleOrNull()
            ?: candidates.singleOrNull()
            ?: return
        if (parameterIndex < 0) {
            if (!isReferenceDescriptor(resolved.descriptor.substringAfter(')'))) return
            facts.record(methodFact(owner, methodRef.name, resolved.descriptor, "return", null, value))
            return
        }
        val parameterType = parameterDescriptors.getOrNull(parameterIndex) ?: return
        if (!isReferenceDescriptor(parameterType)) return
        facts.record(
            methodFact(owner, methodRef.name, resolved.descriptor, "parameter", parameterIndex, value)
        )
    }

    private data class DefaultLibraryModelsSnapshot(
        val nullableReturns: List<RawMethodRef>,
        val nonNullReturns: List<RawMethodRef>,
        val explicitlyNullableParameters: List<Pair<RawMethodRef, Int>>,
        val nonNullParameters: List<Pair<RawMethodRef, Int>>,
        val nullableFields: List<RawFieldRef>,
    )

    private data class RawMethodRef(
        val owner: String,
        val name: String,
        val fullMethodSig: String,
    )

    private data class RawFieldRef(
        val owner: String,
        val name: String,
    )

    private fun loadDefaultLibraryModels(): DefaultLibraryModelsSnapshot? {
        return try {
            val configClass = Class.forName("com.uber.nullaway.Config")
            val config = Proxy.newProxyInstance(
                configClass.classLoader,
                arrayOf(configClass),
                InvocationHandler { _, method, _ -> defaultValue(method) },
            )
            val modelsClass = Class.forName(
                "com.uber.nullaway.handlers.LibraryModelsHandler\$DefaultLibraryModels"
            )
            val constructor = modelsClass.getDeclaredConstructor(configClass)
            constructor.isAccessible = true
            val models = constructor.newInstance(config)

            fun method(name: String): Method = modelsClass.getMethod(name).apply { isAccessible = true }
            fun methodRefs(name: String): List<RawMethodRef> {
                val result = method(name).invoke(models) as? Iterable<*> ?: return emptyList()
                return result.mapNotNull { raw ->
                    raw?.let { readMethodRef(it) }
                }
            }
            fun methodParameters(name: String): List<Pair<RawMethodRef, Int>> {
                val value = method(name).invoke(models) ?: return emptyList()
                return multimapEntries(value).mapNotNull { (key, index) ->
                    val ref = readMethodRef(key) ?: return@mapNotNull null
                    val parameterIndex = index as? Int ?: return@mapNotNull null
                    ref to parameterIndex
                }
            }
            fun fieldRefs(name: String): List<RawFieldRef> {
                val result = method(name).invoke(models) as? Iterable<*> ?: return emptyList()
                return result.mapNotNull { raw ->
                    raw?.let { readFieldRef(it) }
                }
            }
            DefaultLibraryModelsSnapshot(
                nullableReturns = methodRefs("nullableReturns"),
                nonNullReturns = methodRefs("nonNullReturns"),
                explicitlyNullableParameters = methodParameters("explicitlyNullableParameters"),
                nonNullParameters = methodParameters("nonNullParameters"),
                nullableFields = fieldRefs("nullableFields"),
            )
        } catch (e: LinkageError) {
            System.err.println(
                "warning: cannot read NullAway DefaultLibraryModels in this JVM " +
                    "(${e.javaClass.simpleName}: ${e.message}); " +
                    "run with --add-exports jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED " +
                    "to include it"
            )
            null
        } catch (e: ReflectiveOperationException) {
            System.err.println(
                "warning: cannot read NullAway DefaultLibraryModels " +
                    "(${e.javaClass.simpleName}: ${e.message})"
            )
            null
        } catch (e: RuntimeException) {
            System.err.println(
                "warning: cannot read NullAway DefaultLibraryModels " +
                    "(${e.javaClass.simpleName}: ${e.message})"
            )
            null
        }
    }

    private fun defaultValue(method: Method): Any? {
        val type = method.returnType
        return when {
            type == Boolean::class.javaPrimitiveType -> false
            type == Int::class.javaPrimitiveType -> 0
            Set::class.java.isAssignableFrom(type) -> emptySet<Any>()
            Map::class.java.isAssignableFrom(type) -> emptyMap<Any, Any>()
            else -> null
        }
    }

    private fun readMethodRef(raw: Any): RawMethodRef? {
        return try {
            val cls = raw.javaClass
            val owner = cls.getField("enclosingClass").get(raw) as? String ?: return null
            val name = cls.getField("methodName").get(raw) as? String ?: return null
            val sig = cls.getField("fullMethodSig").get(raw) as? String ?: return null
            RawMethodRef(owner, name, sig)
        } catch (_: ReflectiveOperationException) {
            null
        }
    }

    private fun readFieldRef(raw: Any): RawFieldRef? {
        return try {
            val cls = raw.javaClass
            val ownerMethod = cls.getDeclaredMethod("enclosingClassName").apply { isAccessible = true }
            val nameMethod = cls.getDeclaredMethod("fieldName").apply { isAccessible = true }
            val owner = ownerMethod.invoke(raw) as? String ?: return null
            val name = nameMethod.invoke(raw) as? String ?: return null
            RawFieldRef(owner, name)
        } catch (_: ReflectiveOperationException) {
            null
        }
    }

    private fun multimapEntries(raw: Any): List<Pair<Any, Any>> {
        val entries = raw.javaClass.getMethod("entries").invoke(raw) as? Iterable<*> ?: return emptyList()
        return entries.mapNotNull { entry ->
            val mapEntry = entry as? Map.Entry<*, *> ?: return@mapNotNull null
            val key = mapEntry.key ?: return@mapNotNull null
            val value = mapEntry.value ?: return@mapNotNull null
            key to value
        }
    }

    // ---------------------------------------------------------------------
    // Java signature parsing and JVM descriptor erasure
    // ---------------------------------------------------------------------

    private data class ParsedMethod(
        val name: String,
        val returnType: String,
        val parameterTypes: List<String>,
        val typeVariables: Set<String>,
    )

    private fun parseFullMethodSignature(signature: String): ParsedMethod? {
        val open = signature.indexOf('(')
        val close = signature.lastIndexOf(')')
        if (open < 0 || close < open) return null
        val before = signature.substring(0, open).trim()
        val nameMatch = Regex("([A-Za-z_$][A-Za-z0-9_$]*)\\s*$").find(before) ?: return null
        val name = nameMatch.groupValues[1]
        val prefix = before.substring(0, nameMatch.range.first).trim()
        val typeVariables = LinkedHashSet<String>()
        var returnPart = prefix
        if (returnPart.startsWith("<")) {
            val end = matchingAngle(returnPart, 0) ?: return null
            collectTypeVariables(returnPart.substring(1, end), typeVariables)
            returnPart = returnPart.substring(end + 1).trim()
        }
        val returnType = leadingTypeToken(returnPart) ?: return null
        val rest = returnPart.substring(returnType.length).trim()
        if (rest.startsWith("<")) {
            val end = matchingAngle(rest, 0) ?: return null
            collectTypeVariables(rest.substring(1, end), typeVariables)
        }
        val parameterTypes = splitTopLevel(signature.substring(open + 1, close), ',')
        return ParsedMethod(name, returnType, parameterTypes, typeVariables)
    }

    private fun parseDefaultMethodSignature(signature: String): ParsedMethod? {
        val open = signature.indexOf('(')
        val close = signature.lastIndexOf(')')
        if (open < 0 || close < open) return null
        val before = signature.substring(0, open).trim()
        val nameMatch = Regex("([A-Za-z_$][A-Za-z0-9_$]*)\\s*$").find(before) ?: return null
        val name = nameMatch.groupValues[1]
        val prefix = before.substring(0, nameMatch.range.first).trim()
        val typeVariables = LinkedHashSet<String>()
        if (prefix.startsWith("<")) {
            val end = matchingAngle(prefix, 0) ?: return null
            collectTypeVariables(prefix.substring(1, end), typeVariables)
        }
        val parameterTypes = splitTopLevel(signature.substring(open + 1, close), ',')
        return ParsedMethod(name, "void", parameterTypes, typeVariables)
    }

    private fun matchingAngle(text: String, start: Int): Int? {
        var depth = 0
        var i = start
        while (i < text.length) {
            when (text[i]) {
                '<' -> depth++
                '>' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return null
    }

    private fun collectTypeVariables(content: String, target: MutableSet<String>) {
        for (part in splitTopLevel(content, ',')) {
            val name = part.trim().substringBefore(' ').trim()
            if (name.isNotEmpty()) target.add(name)
        }
    }

    private fun leadingTypeToken(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        var depth = 0
        var i = 0
        while (i < trimmed.length) {
            val c = trimmed[i]
            when (c) {
                '<' -> depth++
                '>' -> depth--
                ' ', '\t' -> if (depth == 0) break
            }
            i++
        }
        return trimmed.substring(0, i).takeIf { it.isNotEmpty() }
    }

    private fun splitTopLevel(text: String, delimiter: Char): List<String> {
        val result = ArrayList<String>()
        var depth = 0
        var start = 0
        for (i in text.indices) {
            when (text[i]) {
                '<' -> depth++
                '>' -> if (depth > 0) depth--
                delimiter -> if (depth == 0) {
                    result.add(text.substring(start, i).trim())
                    start = i + 1
                }
            }
        }
        val tail = text.substring(start).trim()
        if (tail.isNotEmpty()) result.add(tail)
        return result
    }

    private fun descriptorFor(
        rawType: String,
        typeVariables: Set<String>,
        index: ClasspathIndex,
    ): String? {
        var type = rawType.trim()
        while (type.startsWith("@")) {
            var i = 1
            while (i < type.length && (type[i].isLetterOrDigit() || type[i] in "._$")) i++
            if (i < type.length && type[i] == '(') {
                var depth = 1
                i++
                while (i < type.length && depth > 0) {
                    if (type[i] == '(') depth++
                    if (type[i] == ')') depth--
                    i++
                }
            }
            type = type.substring(i).trim()
        }
        if (type.startsWith("?")) {
            val extendsBound = type.removePrefix("?").trim().removePrefix("extends").trim()
            return if (extendsBound.isEmpty() || extendsBound == "extends") {
                "Ljava/lang/Object;"
            } else {
                descriptorFor(extendsBound, typeVariables, index)
            }
        }
        var dimensions = 0
        while (true) {
            when {
                type.endsWith("[]") -> {
                    dimensions++
                    type = type.removeSuffix("[]").trim()
                }
                type.endsWith("...") -> {
                    dimensions++
                    type = type.removeSuffix("...").trim()
                }
                else -> break
            }
        }
        val base = eraseGenerics(type)?.trim() ?: return null
        if (base.isEmpty()) return null
        val descriptor = when {
            base in PRIMITIVE_DESCRIPTORS -> PRIMITIVE_DESCRIPTORS.getValue(base)
            base in typeVariables || Regex("[A-Z]").matches(base) -> "Ljava/lang/Object;"
            base in SIMPLE_JAVA_LANG_TYPES -> "L${SIMPLE_JAVA_LANG_TYPES.getValue(base)};"
            else -> index.resolveClass(base)?.let { "L$it;" }
        } ?: return null
        return if (dimensions == 0) descriptor else "[".repeat(dimensions) + descriptor
    }

    private fun eraseGenerics(type: String): String? {
        val result = StringBuilder()
        var depth = 0
        for (c in type) {
            when (c) {
                '<' -> depth++
                '>' -> {
                    if (depth == 0) return null
                    depth--
                }
                else -> if (depth == 0) result.append(c)
            }
        }
        return if (depth == 0) result.toString() else null
    }

    private fun isReferenceDescriptor(descriptor: String): Boolean {
        val first = descriptor.firstOrNull() ?: return false
        return first == 'L' || first == '['
    }

    private fun methodFact(
        owner: String,
        name: String,
        descriptor: String,
        elementKind: String,
        parameterIndex: Int?,
        value: String,
    ): Fact = Fact(owner, name, descriptor, "method", elementKind, parameterIndex, value)

    private fun classifyAnnotation(annotation: String): String? =
        classifyNullabilityAnnotation(annotation)

    private fun parameterCount(descriptor: String): Int {
        var index = 1
        var count = 0
        while (index < descriptor.length && descriptor[index] != ')') {
            while (descriptor[index] == '[') index++
            if (descriptor[index] == 'L') {
                index = descriptor.indexOf(';', index) + 1
            } else {
                index++
            }
            count++
        }
        return count
    }

    private class FactCollector(
        private val defaultOrigin: FactOrigin = FactOrigin.UNKNOWN,
    ) {
        private val facts = LinkedHashMap<String, Fact>()

        val size: Int get() = facts.size

        fun all(): List<Fact> = facts.values.toList()

        fun record(fact: Fact) {
            val tagged = if (fact.origin == FactOrigin.UNKNOWN) {
                fact.copy(origin = defaultOrigin)
            } else {
                fact
            }
            val key = tagged.key()
            val existing = facts[key]
            if (existing == null || shouldReplace(existing, tagged)) {
                facts[key] = tagged
            }
        }

        private fun shouldReplace(existing: Fact, incoming: Fact): Boolean {
            if (incoming.origin.priority != existing.origin.priority) {
                return incoming.origin.priority > existing.origin.priority
            }
            return existing.value == "nonNull" && incoming.value == "nullable"
        }

        fun sortedFacts(): List<Fact> = facts.values.sortedWith(
            compareBy(
                { it.owner },
                { it.name },
                { it.descriptor },
                { it.subjectKind },
                { it.elementKind },
                { it.parameterIndex ?: -1 },
            )
        )
    }

    private class ClasspathIndex(private val classLoader: ClassLoader) {
        private val bytes = HashMap<String, ByteArray?>()
        private val resolvedNames = HashMap<String, String?>()
        private val methodCache = HashMap<String, List<ClassMethod>>()
        private val fieldCache = HashMap<String, Map<String, ClassField>>()
        private val classTypeParameterCache = HashMap<String, List<String>>()
        private val nullabilityCache = HashMap<String, ClassFileNullability>()

        fun originalAnnotations(fact: Fact): List<NullabilityAnnotation> {
            if (fact.subjectKind == "field" || fact.elementKind == "field") {
                return nullability(fact.owner)?.field(fact.name, fact.descriptor).orEmpty()
            }
            val nullability = nullability(fact.owner) ?: return emptyList()
            return when (fact.elementKind) {
                "return" -> nullability.methodReturn(fact.name, fact.descriptor)
                "parameter" -> fact.parameterIndex?.let {
                    nullability.methodParameter(fact.name, fact.descriptor, it)
                }.orEmpty()
                else -> emptyList()
            }
        }

        private fun nullability(owner: String): ClassFileNullability? {
            if (nullabilityCache.containsKey(owner)) return nullabilityCache[owner]
            val data = classBytes(owner) ?: return null
            val parsed = ClassFileNullability.read(data)
            nullabilityCache[owner] = parsed
            return parsed
        }

        fun resolveClass(javaName: String): String? {
            if (resolvedNames.containsKey(javaName)) return resolvedNames[javaName]
            val result = resolveClassUncached(javaName.trim())
            resolvedNames[javaName] = result
            return result
        }

        private fun resolveClassUncached(raw: String): String? {
            if (raw.isEmpty()) return null
            if (raw.contains('/')) return raw.takeIf { classBytes(it) != null }
            val flat = raw.replace('.', '/')
            if (classBytes(flat) != null) return flat
            val parts = raw.split('.')
            for (split in parts.size - 1 downTo 1) {
                val prefix = parts.subList(0, split).joinToString(".")
                val suffix = parts.subList(split, parts.size).joinToString("$")
                val candidate = "$prefix.$suffix".replace('.', '/')
                if (classBytes(candidate) != null) return candidate
            }
            return null
        }

        fun methods(internalName: String): List<ClassMethod> {
            return methodCache.getOrPut(internalName) {
                val data = classBytes(internalName) ?: return@getOrPut emptyList()
                val methods = ArrayList<ClassMethod>()
                ClassReader(data).accept(
                    object : ClassVisitor(Opcodes.ASM9) {
                        override fun visitMethod(
                            access: Int,
                            name: String,
                            descriptor: String,
                            signature: String?,
                            exceptions: Array<out String>?,
                        ): MethodVisitor? {
                            methods.add(
                                ClassMethod(
                                    name,
                                    descriptor,
                                    signature,
                                    isBridge = access and Opcodes.ACC_BRIDGE != 0,
                                    isSynthetic = access and Opcodes.ACC_SYNTHETIC != 0,
                                )
                            )
                            return null
                        }
                    },
                    ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
                )
                methods
            }
        }

        fun fields(owner: String): Map<String, ClassField> {
            return fieldCache.getOrPut(owner) {
                val data = classBytes(owner) ?: return@getOrPut emptyMap()
                val fields = LinkedHashMap<String, ClassField>()
                ClassReader(data).accept(
                    object : ClassVisitor(Opcodes.ASM9) {
                        override fun visitField(
                            access: Int,
                            name: String,
                            descriptor: String,
                            signature: String?,
                            value: Any?,
                        ): FieldVisitor? {
                            if (access and Opcodes.ACC_SYNTHETIC == 0) {
                                fields[name] = ClassField(descriptor, signature)
                            }
                            return null
                        }
                    },
                    ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
                )
                fields
            }
        }

        fun fieldDescriptor(owner: String, fieldName: String): String? = fields(owner)[fieldName]?.descriptor

        fun classTypeParameterNames(owner: String): List<String> {
            return classTypeParameterCache.getOrPut(owner) {
                val data = classBytes(owner) ?: return@getOrPut emptyList()
                var signature: String? = null
                ClassReader(data).accept(
                    object : ClassVisitor(Opcodes.ASM9) {
                        override fun visit(
                            version: Int,
                            access: Int,
                            name: String,
                            classSignature: String?,
                            superName: String?,
                            interfaces: Array<out String>?,
                        ) {
                            signature = classSignature
                        }
                    },
                    ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
                )
                val classSignature = signature ?: return@getOrPut emptyList()
                val names = ArrayList<String>()
                SignatureReader(classSignature).accept(
                    object : SignatureVisitor(Opcodes.ASM9) {
                        override fun visitFormalTypeParameter(name: String) {
                            names.add(name)
                        }

                        override fun visitClassBound(): SignatureVisitor = ignoreSignatureVisitor()

                        override fun visitInterfaceBound(): SignatureVisitor = ignoreSignatureVisitor()

                        override fun visitSuperclass(): SignatureVisitor = ignoreSignatureVisitor()

                        override fun visitInterface(): SignatureVisitor = ignoreSignatureVisitor()
                    }
                )
                names
            }
        }

        fun readClassBytes(owner: String): ByteArray? = classBytes(owner)

        private fun classBytes(internalName: String): ByteArray? {
            if (bytes.containsKey(internalName)) return bytes[internalName]
            val path = "$internalName.class"
            val loaders = listOfNotNull(
                classLoader,
                Thread.currentThread().contextClassLoader,
                ClassLoader.getSystemClassLoader(),
                ClassLoader.getPlatformClassLoader(),
            ).distinct()
            var data: ByteArray? = null
            for (loader in loaders) {
                data = loader.getResourceAsStream(path)?.use { it.readBytes() }
                if (data != null) break
            }
            if (data == null) {
                data = ClassLoader.getSystemResourceAsStream(path)?.use { it.readBytes() }
            }
            if (data == null) {
                data = ClassLoader.getPlatformClassLoader().getResourceAsStream(path)?.use { it.readBytes() }
            }
            bytes[internalName] = data
            return data
        }
    }

    private data class ClassField(
        val descriptor: String,
        val signature: String?,
    )

    private data class ClassMethod(
        val name: String,
        val descriptor: String,
        val signature: String?,
        val isBridge: Boolean = false,
        val isSynthetic: Boolean = false,
    ) {
        fun parameterDescriptors(): List<String> {
            val close = descriptor.indexOf(')')
            if (close < 0) return emptyList()
            val result = ArrayList<String>()
            var index = 1
            while (index < close) {
                val start = index
                while (descriptor[index] == '[') index++
                if (descriptor[index] == 'L') {
                    index = descriptor.indexOf(';', index) + 1
                } else {
                    index++
                }
                result.add(descriptor.substring(start, index))
            }
            return result
        }
    }

    private val PRIMITIVE_DESCRIPTORS = mapOf(
        "void" to "V",
        "boolean" to "Z",
        "byte" to "B",
        "short" to "S",
        "char" to "C",
        "int" to "I",
        "long" to "J",
        "float" to "F",
        "double" to "D",
    )

    private val SIMPLE_JAVA_LANG_TYPES = mapOf(
        "Object" to "java/lang/Object",
        "String" to "java/lang/String",
        "Class" to "java/lang/Class",
        "Throwable" to "java/lang/Throwable",
        "Exception" to "java/lang/Exception",
        "RuntimeException" to "java/lang/RuntimeException",
        "CharSequence" to "java/lang/CharSequence",
        "Comparable" to "java/lang/Comparable",
        "Iterable" to "java/lang/Iterable",
        "Number" to "java/lang/Number",
        "Integer" to "java/lang/Integer",
        "Long" to "java/lang/Long",
        "Boolean" to "java/lang/Boolean",
        "Double" to "java/lang/Double",
        "Float" to "java/lang/Float",
        "Short" to "java/lang/Short",
        "Byte" to "java/lang/Byte",
        "Character" to "java/lang/Character",
        "Void" to "java/lang/Void",
    )
}
