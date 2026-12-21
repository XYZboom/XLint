package com.github.tnoalex.runner

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class NullAwayLibraryModelsConverterTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `converts bundled JSpecify JDK models`() {
        val stream = NullAwayLibraryModelsConverterTest::class.java.classLoader
            .getResourceAsStream("jspecify-jdk.astubx")
            ?: error("jspecify-jdk.astubx should be on the test classpath")
        val result = stream.use { NullAwayLibraryModelsConverter.convertJSpecifyJdk(it) }

        assertTrue(result.facts.size > 2500, "expected broad JDK coverage, got ${result.facts.size}")
        assertEquals(
            "nullable",
            find(
                result.facts,
                "java/util/Properties",
                "getProperty",
                "(Ljava/lang/String;)Ljava/lang/String;",
                "return",
            ),
        )
        assertEquals(
            "nullable",
            find(
                result.facts,
                "java/util/Map",
                "get",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                "return",
            ),
        )
        assertEquals(
            "nullable",
            find(
                result.facts,
                "java/util/Map",
                "get",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                "parameter",
                0,
            ),
        )
        assertEquals(
            "nullable",
            find(
                result.facts,
                "java/lang/IllegalArgumentException",
                "<init>",
                "(Ljava/lang/String;)V",
                "parameter",
                0,
            ),
        )
        assertEquals(
            "nullable",
            find(
                result.facts,
                "java/awt/Container",
                "layoutMgr",
                "Ljava/awt/LayoutManager;",
                "field",
            ),
        )
        assertEquals(
            "nullable",
            find(
                result.facts,
                "java/lang/Class",
                "getAnnotation",
                "(Ljava/lang/Class;)Ljava/lang/annotation/Annotation;",
                "return",
            ),
        )
        assertTrue(
            result.facts.none { it.owner == "java/lang/Object" && it.name == "hashCode" },
            "unsupported/unannotated declarations must stay UNKNOWN",
        )
    }

    @Test
    fun `parses astubx signatures, annotations, fields and erasure`() {
        val astubx = buildAstubx(
            methods = listOf(
                "java.lang.System:java.lang.String getProperty(java.lang.String)" to
                    "org.jspecify.annotations.Nullable",
                "java.util.Optional:T orElse(T)" to "org.jspecify.annotations.Nullable",
                "java.lang.Class:A <A>getAnnotation(java.lang.Class<A>)" to
                    "org.jspecify.annotations.Nullable",
                "java.lang.String:java.lang.String intern()" to "org.jspecify.annotations.NonNull",
                "java.lang.String:int length()" to "org.jspecify.annotations.Nullable",
            ),
            arguments = listOf(
                Triple("java.lang.String:boolean equals(java.lang.Object)", 0, "org.jspecify.annotations.Nullable"),
                Triple("java.util.Properties:java.lang.String getProperty(java.lang.String)", 0, "javax.annotation.CheckForNull"),
            ),
            nullableFields = mapOf("java.awt.Container" to listOf("layoutMgr")),
        )
        val result = NullAwayLibraryModelsConverter.convertJSpecifyJdk(astubx.inputStream())

        assertEquals(
            "nullable",
            find(result.facts, "java/lang/System", "getProperty", "(Ljava/lang/String;)Ljava/lang/String;", "return"),
        )
        assertEquals(
            "nullable",
            find(result.facts, "java/util/Optional", "orElse", "(Ljava/lang/Object;)Ljava/lang/Object;", "return"),
        )
        assertEquals(
            "nullable",
            find(
                result.facts,
                "java/lang/Class",
                "getAnnotation",
                "(Ljava/lang/Class;)Ljava/lang/annotation/Annotation;",
                "return",
            ),
        )
        assertEquals(
            "nonNull",
            find(result.facts, "java/lang/String", "intern", "()Ljava/lang/String;", "return"),
        )
        assertEquals(
            "nullable",
            find(result.facts, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", "parameter", 0),
        )
        assertEquals(
            "nullable",
            find(
                result.facts,
                "java/util/Properties",
                "getProperty",
                "(Ljava/lang/String;)Ljava/lang/String;",
                "parameter",
                0,
            ),
        )
        assertEquals(
            "nullable",
            find(result.facts, "java/awt/Container", "layoutMgr", "Ljava/awt/LayoutManager;", "field"),
        )
        assertTrue(result.facts.none { it.name == "length" }, "primitive return must not become a fact")
    }

    @Test
    fun `expands NullMarked classes while explicit nullable facts win`() {
        val astubx = buildAstubx(
            methods = listOf(
                "java.lang.System:java.lang.String getProperty(java.lang.String)" to
                    "org.jspecify.annotations.Nullable",
            ),
            nullMarkedClasses = listOf("java.lang.System", "java.lang.Thread"),
        )
        val result = NullAwayLibraryModelsConverter.convertJSpecifyJdk(astubx.inputStream())

        assertEquals(
            "nullable",
            find(result.facts, "java/lang/System", "getProperty", "(Ljava/lang/String;)Ljava/lang/String;", "return"),
        )
        assertEquals(
            "nonNull",
            find(result.facts, "java/lang/System", "lineSeparator", "()Ljava/lang/String;", "return"),
        )
        assertEquals(
            "nonNull",
            find(result.facts, "java/lang/System", "out", "Ljava/io/PrintStream;", "field"),
        )
        assertEquals(
            "nonNull",
            find(result.facts, "java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", "return"),
        )
    }

    @Test
    fun `does not synthesize nonNull for nullable-bounded type variables`() {
        val astubx = buildAstubx(
            methodUpperBounds = mapOf(
                "java.lang.String:R <R>transform(java.util.function.Function<? super java.lang.String,? extends R>)" to
                    listOf(0),
            ),
            classUpperBounds = mapOf("java.util.List" to listOf(0)),
            nullMarkedClasses = listOf("java.util.List", "java.lang.String"),
        )
        val result = NullAwayLibraryModelsConverter.convertJSpecifyJdk(astubx.inputStream())

        assertEquals(
            null,
            find(result.facts, "java/util/List", "get", "(I)Ljava/lang/Object;", "return"),
        )
        assertEquals(
            null,
            find(result.facts, "java/util/List", "add", "(Ljava/lang/Object;)Z", "parameter", 0),
        )
        assertEquals(
            "nonNull",
            find(result.facts, "java/util/List", "iterator", "()Ljava/util/Iterator;", "return"),
        )
        assertEquals(
            null,
            find(
                result.facts,
                "java/lang/String",
                "transform",
                "(Ljava/util/function/Function;)Ljava/lang/Object;",
                "return",
            ),
        )
    }

    @Test
    fun `skips nullable-bounded type variables in multi-variable classes and multi-parameter methods`() {
        val astubx = buildAstubx(
            methodUpperBounds = mapOf(
                "java.util.Objects:int <T>compare(T,T,java.util.Comparator<? super T>)" to listOf(0),
            ),
            classUpperBounds = mapOf(
                "java.util.Map" to listOf(0, 1),
                "java.util.List" to listOf(0),
                "java.util.function.Function" to listOf(0, 1),
            ),
            nullMarkedClasses = listOf(
                "java.util.Map",
                "java.util.List",
                "java.util.function.Function",
                "java.util.Objects",
            ),
        )
        val result = NullAwayLibraryModelsConverter.convertJSpecifyJdk(astubx.inputStream())

        fun hasFact(owner: String, name: String, descriptor: String, element: String, index: Int? = null): Boolean =
            find(result.facts, owner, name, descriptor, element, index) != null

        assertEquals(false, hasFact("java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", "return"))
        assertEquals(false, hasFact("java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", "parameter", 0))
        assertEquals(false, hasFact("java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", "parameter", 1))
        assertEquals(false, hasFact("java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", "return"))
        assertEquals(true, hasFact("java/util/Map", "values", "()Ljava/util/Collection;", "return"))

        assertEquals(false, hasFact("java/util/List", "set", "(ILjava/lang/Object;)Ljava/lang/Object;", "parameter", 1))
        assertEquals(false, hasFact("java/util/List", "set", "(ILjava/lang/Object;)Ljava/lang/Object;", "return"))
        assertEquals(false, hasFact("java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", "return"))
        assertEquals(false, hasFact("java/util/function/Function", "apply", "(Ljava/lang/Object;)Ljava/lang/Object;", "parameter", 0))

        assertEquals(
            false,
            hasFact(
                "java/util/Objects",
                "compare",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/util/Comparator;)I",
                "parameter",
                0,
            ),
        )
        assertEquals(
            false,
            hasFact(
                "java/util/Objects",
                "compare",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/util/Comparator;)I",
                "parameter",
                1,
            ),
        )
        assertEquals(
            true,
            hasFact(
                "java/util/Objects",
                "compare",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/util/Comparator;)I",
                "parameter",
                2,
            ),
        )
    }

    @Test
    fun `converts DefaultLibraryModels direct facts only`() {
        val result = NullAwayLibraryModelsConverter.convertDefaultLibraryModels()

        assertTrue(result.facts.isNotEmpty())
        assertEquals(
            "nullable",
            find(result.facts, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", "return"),
        )
        assertEquals(
            "nullable",
            find(result.facts, "java/lang/Throwable", "getMessage", "()Ljava/lang/String;", "return"),
        )
        assertEquals(
            "nullable",
            find(result.facts, "java/util/Optional", "ofNullable", "(Ljava/lang/Object;)Ljava/util/Optional;", "parameter", 0),
        )
        assertEquals(
            "nonNull",
            find(
                result.facts,
                "com/google/common/base/Function",
                "apply",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                "return",
            ),
        )
        assertFalse(
            result.facts.any { it.owner == "java/util/Objects" && it.name == "toString" },
            "behavioral contracts must not be converted into static facts",
        )
    }

    @Test
    fun `retains Android DefaultLibraryModels when Android classes are on classpath`() {
        val jar = File(tempDir.toFile(), "android-stub.jar")
        JarOutputStream(jar.outputStream()).use { out ->
            writeStubClass(
                out,
                "android/app/Activity",
                methodName = "findViewById",
                descriptor = "(I)Landroid/view/View;",
            )
            writeStubClass(out, "android/view/View")
        }

        val loader = URLClassLoader(arrayOf(jar.toURI().toURL()), javaClass.classLoader)
        loader.use {
            val result = NullAwayLibraryModelsConverter.convertDefaultLibraryModels(it)
            assertEquals(
                "nonNull",
                find(
                    result.facts,
                    "android/app/Activity",
                    "findViewById",
                    "(I)Landroid/view/View;",
                    "return",
                ),
            )
        }
    }

    @Test
    fun `main uses lookup classpath for Android DefaultLibraryModels`() {
        val jar = File(tempDir.toFile(), "android-lookup.jar")
        JarOutputStream(jar.outputStream()).use { out ->
            writeStubClass(
                out,
                "android/app/Activity",
                methodName = "findViewById",
                descriptor = "(I)Landroid/view/View;",
            )
            writeStubClass(out, "android/view/View")
        }
        val output = File(tempDir.toFile(), "lookup-snapshot.json")
        NullAwayLibraryModelsConverter.main(
            arrayOf(
                output.absolutePath,
                "--lookup-classpath",
                jar.absolutePath,
                "--skip-jspecify-jdk",
            )
        )
        val json = output.readText()
        assertTrue(json.contains("android/app/Activity"))
        assertTrue(json.contains("findViewById"))
        assertTrue(json.contains("\"nonNull\""))
    }

    @Test
    fun `main harvests Android SDK declaration annotations`() {
        val androidJar = File(tempDir.toFile(), "android.jar")
        JarOutputStream(androidJar.outputStream()).use { out ->
            writeAnnotatedAndroidStub(out)
        }
        val output = File(tempDir.toFile(), "android-snapshot.json")
        NullAwayLibraryModelsConverter.main(
            arrayOf(
                output.absolutePath,
                "--lookup-classpath",
                androidJar.absolutePath,
                "--skip-jspecify-jdk",
                "--skip-default-library-models",
                "--skip-curated-models",
            )
        )
        val root = JsonParser.parseString(output.readText()).asJsonObject
        val facts = root.getAsJsonArray("facts").map { it.asJsonObject }
        fun value(owner: String, name: String, descriptor: String, element: String, parameter: Int? = null): String? {
            return facts.firstOrNull { fact ->
                val subject = fact.getAsJsonObject("subject")
                val elem = fact.getAsJsonObject("element")
                subject.get("owner").asString == owner &&
                    subject.get("name").asString == name &&
                    subject.get("descriptor").asString == descriptor &&
                    elem.get("kind").asString == element &&
                    (parameter == null || elem.get("index").asInt == parameter)
            }?.get("value")?.asString
        }

        assertEquals(
            "nullable",
            value(
                "android/content/TestContext",
                "get",
                "(Ljava/lang/String;)Ljava/lang/String;",
                "return",
            ),
        )
        assertEquals(
            "nonNull",
            value(
                "android/content/TestContext",
                "get",
                "(Ljava/lang/String;)Ljava/lang/String;",
                "parameter",
                0,
            ),
        )
        assertEquals(
            "nonNull",
            value(
                "android/content/TestContext",
                "require",
                "(Ljava/lang/String;)V",
                "parameter",
                0,
            ),
        )
        assertEquals(
            "nullable",
            value(
                "android/content/TestContext",
                "nullableName",
                "Ljava/lang/String;",
                "field",
            ),
        )
        assertEquals(
            null,
            value(
                "android/content/TestContext",
                "count",
                "()I",
                "return",
            ),
        )
    }

    @Test
    fun `curated models cover unannotated hot APIs`() {
        val result = NullAwayLibraryModelsConverter.convert(
            includeJSpecifyJdk = false,
            includeDefaultLibraryModels = false,
        )
        assertEquals(
            "nonNull",
            find(result.facts, "java/nio/ByteBuffer", "allocateDirect", "(I)Ljava/nio/ByteBuffer;", "return"),
        )
        assertEquals(
            "nonNull",
            find(
                result.facts,
                "android/content/ContextWrapper",
                "getBaseContext",
                "()Landroid/content/Context;",
                "return",
            ),
        )
        assertEquals(
            "nonNull",
            find(
                result.facts,
                "android/os/Environment",
                "getExternalStoragePublicDirectory",
                "(Ljava/lang/String;)Ljava/io/File;",
                "return",
            ),
        )
        assertEquals(
            "nullable",
            find(
                result.facts,
                "android/graphics/BitmapFactory",
                "decodeResource",
                "(Landroid/content/res/Resources;I)Landroid/graphics/Bitmap;",
                "return",
            ),
        )
    }

    private fun writeAnnotatedAndroidStub(out: JarOutputStream) {
        val writer = ClassWriter(0)
        writer.visit(
            Opcodes.V1_8,
            Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT,
            "android/content/TestContext",
            null,
            "java/lang/Object",
            null,
        )
        val field = writer.visitField(Opcodes.ACC_PUBLIC, "nullableName", "Ljava/lang/String;", null, null)
        field.visitAnnotation("Landroid/annotation/Nullable;", false).visitEnd()
        field.visitEnd()
        val get = writer.visitMethod(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT,
            "get",
            "(Ljava/lang/String;)Ljava/lang/String;",
            null,
            null,
        )
        get.visitAnnotation("Landroid/annotation/Nullable;", false).visitEnd()
        get.visitParameterAnnotation(0, "Landroidx/annotation/RecentlyNonNull;", false).visitEnd()
        get.visitEnd()
        val require = writer.visitMethod(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT,
            "require",
            "(Ljava/lang/String;)V",
            null,
            null,
        )
        require.visitParameterAnnotation(0, "Landroid/annotation/NonNull;", false).visitEnd()
        require.visitEnd()
        val count = writer.visitMethod(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT,
            "count",
            "()I",
            null,
            null,
        )
        count.visitAnnotation("Landroid/annotation/Nullable;", false).visitEnd()
        count.visitEnd()
        writer.visitEnd()
        out.putNextEntry(JarEntry("android/content/TestContext.class"))
        out.write(writer.toByteArray())
        out.closeEntry()
    }

    private fun writeStubClass(
        out: JarOutputStream,
        internalName: String,
        methodName: String? = null,
        descriptor: String? = null,
    ) {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null)
        if (methodName != null && descriptor != null) {
            val method = writer.visitMethod(Opcodes.ACC_PUBLIC, methodName, descriptor, null, null)
            method.visitCode()
            val returnDescriptor = descriptor.substringAfter(')')
            if (returnDescriptor == "V") {
                method.visitInsn(Opcodes.RETURN)
            } else if (returnDescriptor.startsWith("L") || returnDescriptor.startsWith("[")) {
                method.visitInsn(Opcodes.ACONST_NULL)
                method.visitInsn(Opcodes.ARETURN)
            } else {
                method.visitInsn(Opcodes.ICONST_0)
                method.visitInsn(Opcodes.IRETURN)
            }
            method.visitMaxs(1, 2)
            method.visitEnd()
        }
        writer.visitEnd()
        out.putNextEntry(JarEntry("$internalName.class"))
        out.write(writer.toByteArray())
        out.closeEntry()
    }

    @Test
    fun `main writes snapshot json`() {
        val astubxFile = File(tempDir.toFile(), "models.astubx")
        astubxFile.writeBytes(
            buildAstubx(
                methods = listOf(
                    "java.lang.System:java.lang.String getProperty(java.lang.String)" to
                        "org.jspecify.annotations.Nullable",
                ),
            )
        )
        val output = File(tempDir.toFile(), "snapshot.json")
        NullAwayLibraryModelsConverter.main(
            arrayOf(
                output.absolutePath,
                "--jspecify-jdk-astubx",
                astubxFile.absolutePath,
                "--skip-default-library-models",
                "--skip-curated-models",
            )
        )
        val root = JsonParser.parseString(output.readText()).asJsonObject
        assertEquals("0.1", root.get("protocolVersion").asString)
        val facts = root.getAsJsonArray("facts")
        assertEquals(1, facts.size())
        val item = facts[0].asJsonObject
        assertEquals("nullable", item.get("value").asString)
        assertEquals("java/lang/System", item.getAsJsonObject("subject").get("owner").asString)
    }

    private fun find(
        facts: List<NullAwayAnnotatorSnapshotConverter.Fact>,
        owner: String,
        name: String,
        descriptor: String,
        elementKind: String,
        parameterIndex: Int? = null,
    ): String? {
        return facts.firstOrNull { fact ->
            fact.owner == owner &&
                fact.name == name &&
                fact.descriptor == descriptor &&
                fact.elementKind == elementKind &&
                (parameterIndex == null || fact.parameterIndex == parameterIndex)
        }?.value
    }

    private fun buildAstubx(
        methods: List<Pair<String, String>> = emptyList(),
        arguments: List<Triple<String, Int, String>> = emptyList(),
        nullableFields: Map<String, List<String>> = emptyMap(),
        nullMarkedClasses: List<String> = emptyList(),
        methodUpperBounds: Map<String, List<Int>> = emptyMap(),
        classUpperBounds: Map<String, List<Int>> = emptyMap(),
    ): ByteArray {
        val strings = LinkedHashSet<String>()
        methods.forEach { (signature, annotation) ->
            strings.add(signature)
            strings.add(annotation)
        }
        arguments.forEach { (signature, _, annotation) ->
            strings.add(signature)
            strings.add(annotation)
        }
        nullableFields.forEach { (owner, fields) ->
            strings.add(owner)
            fields.forEach { strings.add(it) }
        }
        nullMarkedClasses.forEach { strings.add(it) }
        methodUpperBounds.forEach { (signature, _) -> strings.add(signature) }
        classUpperBounds.forEach { (owner, _) -> strings.add(owner) }
        val stringList = strings.toList()
        fun index(value: String): Int = stringList.indexOf(value)

        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(481874643)
            out.writeInt(stringList.size)
            stringList.forEach { out.writeUTF(it) }
            out.writeInt(0) // packages
            out.writeInt(0) // types
            out.writeInt(methods.size)
            methods.forEach { (signature, annotation) ->
                out.writeInt(index(signature))
                out.writeInt(index(annotation))
            }
            out.writeInt(methodUpperBounds.values.sumOf { it.size })
            methodUpperBounds.forEach { (signature, indices) ->
                indices.forEach { index ->
                    out.writeInt(index(signature))
                    out.writeInt(index)
                }
            }
            out.writeInt(arguments.size)
            arguments.forEach { (signature, parameterIndex, annotation) ->
                out.writeInt(index(signature))
                out.writeInt(parameterIndex)
                out.writeInt(index(annotation))
            }
            out.writeInt(0) // nested annotations
            out.writeInt(nullMarkedClasses.size)
            nullMarkedClasses.forEach { out.writeInt(index(it)) }
            out.writeInt(classUpperBounds.size)
            classUpperBounds.forEach { (owner, indices) ->
                out.writeInt(indices.size)
                indices.forEach { typeVariableIndex ->
                    out.writeInt(index(owner))
                    out.writeInt(typeVariableIndex)
                }
            }
            out.writeInt(nullableFields.size)
            nullableFields.forEach { (owner, fields) ->
                out.writeInt(index(owner))
                out.writeInt(fields.size)
                fields.forEach { out.writeInt(index(it)) }
            }
        }
        return bytes.toByteArray()
    }
}
