package com.github.tnoalex.runner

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
import java.util.zip.ZipFile
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.TypePath
import org.objectweb.asm.TypeReference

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
    fun `original nullable annotation wins over conflicting DefaultLibraryModels fact`() {
        val unannotatedJar = contextCompatJar("contextcompat-unannotated.jar", returnNullable = false)
        val annotatedJar = contextCompatJar("contextcompat-annotated.jar", returnNullable = true)

        URLClassLoader(arrayOf(unannotatedJar.toURI().toURL()), javaClass.classLoader).use { loader ->
            val baseline = NullAwayLibraryModelsConverter.convert(
                includeJSpecifyJdk = false,
                includeDefaultLibraryModels = true,
                includeCuratedModels = false,
                classLoader = loader,
            )
            val modelFact = baseline.facts.firstOrNull {
                it.owner == "androidx/core/content/ContextCompat" &&
                    it.name == "getDrawable" &&
                    it.elementKind == "return"
            }
            assertEquals("nonNull", modelFact?.value)
            assertEquals(FactOrigin.HARDCODED_MODEL, modelFact?.origin)
        }

        URLClassLoader(arrayOf(annotatedJar.toURI().toURL()), javaClass.classLoader).use { loader ->
            val result = NullAwayLibraryModelsConverter.convert(
                includeJSpecifyJdk = false,
                includeDefaultLibraryModels = true,
                includeCuratedModels = false,
                classLoader = loader,
            )
            assertFalse(
                result.facts.any {
                    it.owner == "androidx/core/content/ContextCompat" &&
                        it.name == "getDrawable" &&
                        it.elementKind == "return"
                },
                "original @Nullable must not be overridden by a conflicting DefaultLibraryModels nonNull fact",
            )
        }
    }

    private fun contextCompatJar(name: String, returnNullable: Boolean): File {
        val jar = File(tempDir.toFile(), name)
        JarOutputStream(jar.outputStream()).use { out ->
            writeStubClass(out, "android/content/Context")
            writeStubClass(out, "android/graphics/drawable/Drawable")
            val writer = ClassWriter(0)
            writer.visit(
                Opcodes.V1_8,
                Opcodes.ACC_PUBLIC,
                "androidx/core/content/ContextCompat",
                null,
                "java/lang/Object",
                null,
            )
            val method = writer.visitMethod(
                Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
                "getDrawable",
                "(Landroid/content/Context;I)Landroid/graphics/drawable/Drawable;",
                null,
                null,
            )
            if (returnNullable) {
                method.visitTypeAnnotation(
                    TypeReference.newTypeReference(TypeReference.METHOD_RETURN).value,
                    null,
                    NullabilityOverlayBuilder.JSPECIFY_NULLABLE,
                    true,
                ).visitEnd()
            }
            method.visitCode()
            method.visitInsn(Opcodes.ACONST_NULL)
            method.visitInsn(Opcodes.ARETURN)
            method.visitMaxs(1, 2)
            method.visitEnd()
            writer.visitEnd()
            out.putNextEntry(JarEntry("androidx/core/content/ContextCompat.class"))
            out.write(writer.toByteArray())
            out.closeEntry()
        }
        return jar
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
        val output = File(tempDir.toFile(), "lookup-stub.jar")
        NullAwayLibraryModelsConverter.main(
            arrayOf(
                output.absolutePath,
                "--lookup-classpath",
                jar.absolutePath,
                "--skip-jspecify-jdk",
            )
        )
        assertTrue(output.isFile)
        assertTrue(output.length() > 4)
        val annotations = annotationsInStub(output.toPath(), "android/app/Activity")
        assertTrue(
            annotations.any {
                it.first == "findViewById" && it.second == "return" && it.fourth == "nonNull"
            },
            "expected annotated findViewById in stub jar, got $annotations",
        )
    }

    @Test
    fun `main harvests Android SDK declaration annotations`() {
        val androidJar = File(tempDir.toFile(), "android.jar")
        JarOutputStream(androidJar.outputStream()).use { out ->
            writeAnnotatedAndroidStub(out)
        }
        val output = File(tempDir.toFile(), "android-stub.jar")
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
        val facts = annotationsInStub(output.toPath(), "android/content/TestContext")
        fun value(owner: String, name: String, descriptor: String, element: String, parameter: Int? = null): String? {
            return facts.firstOrNull {
                it.first == name &&
                    it.second == (if (element == "parameter") "parameter:$parameter" else element) &&
                    it.third == descriptor
            }?.fourth
        }

        assertEquals(
            "nullable",
            value(
                "android/content/TestContext",
                "typed",
                "()Ljava/lang/String;",
                "return",
            ),
        )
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
    fun `Android SDK annotations are tagged as original annotations`() {
        val androidJar = File(tempDir.toFile(), "origin-android.jar")
        JarOutputStream(androidJar.outputStream()).use { out ->
            writeAnnotatedAndroidStub(out)
        }
        URLClassLoader(arrayOf(androidJar.toURI().toURL()), javaClass.classLoader).use { loader ->
            val result = NullAwayLibraryModelsConverter.convert(
                includeJSpecifyJdk = false,
                includeDefaultLibraryModels = false,
                includeCuratedModels = false,
                classLoader = loader,
                androidJars = listOf(androidJar),
            )
            val fact = result.facts.first {
                it.owner == "android/content/TestContext" &&
                    it.name == "get" &&
                    it.elementKind == "return"
            }
            assertEquals("nullable", fact.value)
            assertEquals(FactOrigin.ORIGINAL_ANNOTATION, fact.origin)
        }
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

    @Test
    fun `custom curated models stream overrides bundled facts`() {
        val custom = """
            java/nio/ByteBuffer	allocateDirect	(I)Ljava/nio/ByteBuffer;	method	return	-	nullable
        """.trimIndent()
        val result = NullAwayLibraryModelsConverter.convert(
            includeJSpecifyJdk = false,
            includeDefaultLibraryModels = false,
            curatedModels = custom.byteInputStream(),
        )
        assertEquals(
            "nullable",
            find(result.facts, "java/nio/ByteBuffer", "allocateDirect", "(I)Ljava/nio/ByteBuffer;", "return"),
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
        val typed = writer.visitMethod(
            Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT,
            "typed",
            "()Ljava/lang/String;",
            null,
            null,
        )
        typed.visitTypeAnnotation(
            TypeReference.newTypeReference(TypeReference.METHOD_RETURN).value,
            null,
            "Landroid/annotation/Nullable;",
            false,
        ).visitEnd()
        typed.visitEnd()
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
    fun `main writes annotated stub jar`() {
        val astubxFile = File(tempDir.toFile(), "models.astubx")
        astubxFile.writeBytes(
            buildAstubx(
                methods = listOf(
                    "java.lang.System:java.lang.String getProperty(java.lang.String)" to
                        "org.jspecify.annotations.Nullable",
                ),
            )
        )
        val output = File(tempDir.toFile(), "stub.jar")
        NullAwayLibraryModelsConverter.main(
            arrayOf(
                output.absolutePath,
                "--jspecify-jdk-astubx",
                astubxFile.absolutePath,
                "--skip-default-library-models",
                "--skip-curated-models",
            )
        )
        assertTrue(output.isFile)
        val origin = ZipFile(output).use { zip ->
            val entry = zip.getEntry(StubOrigin.MARKER_ENTRY)
            assertTrue(entry != null, "stub jar should record its provenance marker")
            zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8).trim() }
        }
        assertEquals("library-model", origin)
        val annotations = annotationsInStub(output.toPath(), "java/lang/System")
        assertTrue(
            annotations.any {
                it.first == "getProperty" && it.second == "return" && it.third == "(Ljava/lang/String;)Ljava/lang/String;" && it.fourth == "nullable"
            },
            "expected nullable System.getProperty in stub jar, got $annotations",
        )
    }

    private fun find(
        facts: List<StubFact>,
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

    private fun annotationsInStub(
        jar: Path,
        owner: String,
    ): List<Quad> {
        val result = ArrayList<Quad>()
        ZipFile(jar.toFile()).use { zip ->
            val entry = zip.getEntry("$owner.class") ?: return result
            val bytes = zip.getInputStream(entry).use { it.readAllBytes() }
            ClassReader(bytes).accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitField(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor {
                    return object : FieldVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(annotationDescriptor: String, visible: Boolean): org.objectweb.asm.AnnotationVisitor {
                            add(owner, name, "field", descriptor, annotationDescriptor, result)
                            return object : org.objectweb.asm.AnnotationVisitor(Opcodes.ASM9) {}
                        }

                        override fun visitTypeAnnotation(
                            typeRef: Int,
                            typePath: TypePath?,
                            annotationDescriptor: String,
                            visible: Boolean,
                        ): org.objectweb.asm.AnnotationVisitor {
                            add(owner, name, "field", descriptor, annotationDescriptor, result)
                            return object : org.objectweb.asm.AnnotationVisitor(Opcodes.ASM9) {}
                        }
                    }
                }

                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor {
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(descriptor: String, visible: Boolean): org.objectweb.asm.AnnotationVisitor {
                            add(owner, name, "return", descriptor, descriptor, result)
                            return object : org.objectweb.asm.AnnotationVisitor(Opcodes.ASM9) {}
                        }

                        override fun visitTypeAnnotation(
                            typeRef: Int,
                            typePath: TypePath?,
                            annotationDescriptor: String,
                            visible: Boolean,
                        ): org.objectweb.asm.AnnotationVisitor {
                            val ref = TypeReference(typeRef)
                            when (ref.sort) {
                                TypeReference.METHOD_RETURN ->
                                    add(owner, name, "return", descriptor, annotationDescriptor, result)
                                TypeReference.METHOD_FORMAL_PARAMETER ->
                                    add(owner, name, "parameter:${typeRef and 0xFF}", descriptor, annotationDescriptor, result)
                            }
                            return object : org.objectweb.asm.AnnotationVisitor(Opcodes.ASM9) {}
                        }

                        override fun visitParameterAnnotation(
                            parameter: Int,
                            descriptor: String,
                            visible: Boolean,
                        ): org.objectweb.asm.AnnotationVisitor {
                            add(owner, name, "parameter:$parameter", descriptor, descriptor, result)
                            return object : org.objectweb.asm.AnnotationVisitor(Opcodes.ASM9) {}
                        }
                    }
                }
            }, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        }
        return result.sortedWith(compareBy({ it.first }, { it.second }, { it.third }, { it.fourth }))
    }

    private fun add(
        owner: String,
        name: String,
        location: String,
        descriptor: String,
        annotationDescriptor: String,
        result: MutableList<Quad>,
    ) {
        val value = when (annotationDescriptor) {
            "Lorg/jspecify/annotations/Nullable;" -> "nullable"
            "Lorg/jspecify/annotations/NonNull;" -> "nonNull"
            else -> return
        }
        result.add(Quad(name, location, descriptor, value))
    }

    private data class Quad(
        val first: String,
        val second: String,
        val third: String,
        val fourth: String,
    )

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
