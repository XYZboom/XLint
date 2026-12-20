package com.github.tnoalex

import com.github.tnoalex.specs.KotlinCompilerSpec
import io.github.xyzboom.xlint.skeleton.KotlinDeclarationSkeletonGenerator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import javax.tools.DiagnosticCollector
import javax.tools.ToolProvider

class KotlinDeclarationSkeletonGeneratorTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `generates Java-consumable skeletons with Kotlin nullability annotations`() {
        val sourceDir = tempDir.resolve("src/skel")
        Files.createDirectories(sourceDir)
        Files.writeString(
            sourceDir.resolve("Sample.kt"),
            """
            package skel

            class Greeter(val name: String?) {
                fun nullableReturn(value: String?): String? = value
                fun nonNullReturn(value: String): String = value
                var count: Int = 0
            }

            object Util {
                const val VERSION: Int = 1
                @JvmStatic fun fromObject(value: String?): String? = value
            }

            fun topLevelNullable(value: String?): String? = value
            fun topLevelNonNull(value: String): String = value
            """.trimIndent(),
        )
        val outputJar = tempDir.resolve("skeleton.jar")
        val compilerSpec = kotlinCompilerSpec(tempDir.resolve("src"))

        val result = KotlinDeclarationSkeletonGenerator.generate(compilerSpec, outputJar)

        assertTrue(Files.isRegularFile(outputJar))
        assertTrue(result.classCount >= 3, "expected facade, class, and object skeletons; got $result")
        val metadata = inspectJar(outputJar)
        val members = metadata.members
        assertMemberAnnotation(members, "skel/Greeter", "getName", "()Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE)
        assertMemberAnnotation(members, "skel/Greeter", "nullableReturn", "(Ljava/lang/String;)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE)
        assertMemberAnnotation(members, "skel/Greeter", "nonNullReturn", "(Ljava/lang/String;)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)
        assertMemberAnnotation(members, "skel/Greeter", "getCount", "()I", null)
        assertMemberAnnotation(members, "skel/Greeter", "setCount", "(I)V", null)
        assertMemberAnnotation(members, "skel/Greeter", "<init>", "(Ljava/lang/String;)V", "0:${KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE}")
        assertMemberAnnotation(members, "skel/SampleKt", "topLevelNullable", "(Ljava/lang/String;)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE)
        assertMemberAnnotation(members, "skel/SampleKt", "topLevelNonNull", "(Ljava/lang/String;)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)
        assertMemberAnnotation(members, "skel/Util", "fromObject", "(Ljava/lang/String;)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE)
        assertFieldAnnotation(members, "skel/Util", "VERSION", "I", null)
        assertFieldAnnotation(members, "skel/Util", "INSTANCE", "Lskel/Util;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)

        val javaDir = tempDir.resolve("java/use")
        Files.createDirectories(javaDir)
        val javaSource = javaDir.resolve("Use.java")
        Files.writeString(
            javaSource,
            """
            package use;

            import skel.Greeter;
            import skel.SampleKt;
            import skel.Util;

            public class Use {
                public String run(Greeter greeter) {
                    Greeter copy = new Greeter("name");
                    String a = greeter.nonNullReturn("value");
                    String b = greeter.nullableReturn(null);
                    String c = greeter.getName();
                    greeter.setCount(1);
                    int count = greeter.getCount();
                    String d = SampleKt.topLevelNonNull("value");
                    String e = SampleKt.topLevelNullable(null);
                    String f = Util.fromObject(null);
                    int version = Util.VERSION;
                    Object instance = Util.INSTANCE;
                    return a + b + c + d + e + f + count + version + instance + copy;
                }
            }
            """.trimIndent(),
        )
        val classesDir = tempDir.resolve("java-classes")
        Files.createDirectories(classesDir)
        compileJava(javaSource, classesDir, outputJar)
    }

    @Test
    fun `generates JvmOverloads overloads for functions and constructors`() {
        val sourceRoot = tempDir.resolve("overloads-src")
        val sourceDir = sourceRoot.resolve("skel")
        Files.createDirectories(sourceDir)
        Files.writeString(
            sourceDir.resolve("Overloads.kt"),
            """
            package skel

            class Service @JvmOverloads constructor(
                val name: String,
                val retries: Int = 3,
                val tag: String? = null,
            ) {
                @JvmOverloads
                fun format(value: String, upper: Boolean = false, prefix: String? = null): String = value

                @JvmOverloads
                fun allDefaults(a: Int = 1, b: String? = null): String = ""

                @JvmOverloads
                fun withDefault(a: Int, b: String = "x"): String = b

                fun nonOverloaded(a: Int = 1, b: String? = null): String = ""
            }

            class AllDefaults @JvmOverloads constructor(val a: Int = 1, val b: String? = null)

            @JvmOverloads
            fun topLevel(value: String, flag: Boolean = true): String = value
            """.trimIndent(),
        )
        val outputJar = tempDir.resolve("overloads.jar")
        KotlinDeclarationSkeletonGenerator.generate(kotlinCompilerSpec(sourceRoot), outputJar)
        val members = inspectJar(outputJar).members

        assertMemberAnnotation(members, "skel/Service", "<init>", "(Ljava/lang/String;ILjava/lang/String;)V", "0:${KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL}")
        assertMemberAnnotation(members, "skel/Service", "<init>", "(Ljava/lang/String;I)V", "0:${KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL}")
        assertMemberAnnotation(members, "skel/Service", "<init>", "(Ljava/lang/String;)V", "0:${KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL}")
        assertTrue("2:${KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE}" in members.getValue("method:skel/Service#<init>(Ljava/lang/String;ILjava/lang/String;)V"))

        assertMemberAnnotation(members, "skel/Service", "format", "(Ljava/lang/String;ZLjava/lang/String;)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)
        assertTrue("2:${KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE}" in members.getValue("method:skel/Service#format(Ljava/lang/String;ZLjava/lang/String;)Ljava/lang/String;"))
        assertMemberAnnotation(members, "skel/Service", "format", "(Ljava/lang/String;Z)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)
        assertMemberAnnotation(members, "skel/Service", "format", "(Ljava/lang/String;)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)

        assertMemberAnnotation(members, "skel/Service", "allDefaults", "(ILjava/lang/String;)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)
        assertMemberAnnotation(members, "skel/Service", "allDefaults", "(I)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)
        assertMemberAnnotation(members, "skel/Service", "allDefaults", "()Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)
        assertMemberAnnotation(members, "skel/Service", "withDefault", "(I)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)
        assertFalse(members.containsKey("method:skel/Service#nonOverloaded(I)Ljava/lang/String;"))

        assertMemberAnnotation(members, "skel/AllDefaults", "<init>", "(ILjava/lang/String;)V", "1:${KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE}")
        assertMemberAnnotation(members, "skel/AllDefaults", "<init>", "(I)V", null)
        assertMemberAnnotation(members, "skel/AllDefaults", "<init>", "()V", null)
        assertMemberAnnotation(members, "skel/OverloadsKt", "topLevel", "(Ljava/lang/String;Z)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)
        assertMemberAnnotation(members, "skel/OverloadsKt", "topLevel", "(Ljava/lang/String;)Ljava/lang/String;", KotlinDeclarationSkeletonGenerator.JETBRAINS_NONNULL)

        val javaDir = tempDir.resolve("overloads-java/use")
        Files.createDirectories(javaDir)
        val javaSource = javaDir.resolve("UseOverloads.java")
        Files.writeString(
            javaSource,
            """
            package use;

            import skel.AllDefaults;
            import skel.OverloadsKt;
            import skel.Service;

            public class UseOverloads {
                public String run() {
                    Service s1 = new Service("a");
                    Service s2 = new Service("a", 1);
                    Service s3 = new Service("a", 1, null);
                    String a = s1.format("x");
                    String b = s2.format("x", false);
                    String c = s3.format("x", true, null);
                    String d = s2.allDefaults();
                    String e = s2.allDefaults(2);
                    String f = s2.allDefaults(2, null);
                    String g = s2.withDefault(1);
                    String h = OverloadsKt.topLevel("t");
                    String i = OverloadsKt.topLevel("t", false);
                    AllDefaults ad1 = new AllDefaults();
                    AllDefaults ad2 = new AllDefaults(1);
                    AllDefaults ad3 = new AllDefaults(1, null);
                    return a + b + c + d + e + f + g + h + i + ad1 + ad2 + ad3 + s1;
                }
            }
            """.trimIndent(),
        )
        val classesDir = tempDir.resolve("overloads-java-classes")
        Files.createDirectories(classesDir)
        compileJava(javaSource, classesDir, outputJar)
    }

    @Test
    fun `emits InnerClasses metadata for nested classes objects and companions`() {
        val sourceRoot = tempDir.resolve("nested-src")
        val sourceDir = sourceRoot.resolve("skel")
        Files.createDirectories(sourceDir)
        Files.writeString(
            sourceDir.resolve("Outer.kt"),
            """
            package skel

            class Outer {
                class Nested(val value: String?)

                object NestedObject {
                    const val VALUE: Int = 1
                }

                companion object {
                    const val TAG: String = "tag"

                    @JvmStatic
                    fun create(): Outer = Outer()
                }

                inner class Inner(val label: String?)
            }
            """.trimIndent(),
        )
        val outputJar = tempDir.resolve("nested.jar")
        KotlinDeclarationSkeletonGenerator.generate(kotlinCompilerSpec(sourceRoot), outputJar)
        val metadata = inspectJar(outputJar)

        val outerEntries = metadata.innerClasses.getValue("skel/Outer")
        val nestedEntry = outerEntries.single { it.name == "skel/Outer\$Nested" }
        assertEquals("skel/Outer", nestedEntry.outerName)
        assertEquals("Nested", nestedEntry.innerName)
        assertTrue((nestedEntry.access and Opcodes.ACC_PUBLIC) != 0)
        assertTrue((nestedEntry.access and Opcodes.ACC_STATIC) != 0)

        val nestedObjectEntry = outerEntries.single { it.name == "skel/Outer\$NestedObject" }
        assertEquals("skel/Outer", nestedObjectEntry.outerName)
        assertEquals("NestedObject", nestedObjectEntry.innerName)
        assertTrue((nestedObjectEntry.access and Opcodes.ACC_STATIC) != 0)

        val companionEntry = outerEntries.single { it.name == "skel/Outer\$Companion" }
        assertEquals("skel/Outer", companionEntry.outerName)
        assertEquals("Companion", companionEntry.innerName)
        assertTrue((companionEntry.access and Opcodes.ACC_STATIC) != 0)

        val innerEntry = outerEntries.single { it.name == "skel/Outer\$Inner" }
        assertEquals("skel/Outer", innerEntry.outerName)
        assertEquals("Inner", innerEntry.innerName)
        assertTrue((innerEntry.access and Opcodes.ACC_STATIC) == 0)

        assertTrue(metadata.innerClasses.getValue("skel/Outer\$Nested").any { it.name == "skel/Outer\$Nested" })
        assertEquals(
            outerEntries.size,
            outerEntries.map { it.name }.toSet().size,
            "duplicate InnerClasses entries in skel/Outer: $outerEntries",
        )

        val javaDir = tempDir.resolve("nested-java/use")
        Files.createDirectories(javaDir)
        val javaSource = javaDir.resolve("UseNested.java")
        Files.writeString(
            javaSource,
            """
            package use;

            import skel.Outer;

            public class UseNested {
                public String run() {
                    Outer.Nested nested = new Outer.Nested("v");
                    String value = nested.getValue();
                    int v = Outer.NestedObject.VALUE;
                    Object nestedObject = Outer.NestedObject.INSTANCE;
                    Outer.Companion companion = Outer.Companion.INSTANCE;
                    String tag = Outer.Companion.TAG;
                    Outer outer = Outer.create();
                    Outer.Inner inner = outer.new Inner("label");
                    String label = inner.getLabel();
                    return value + v + nestedObject + companion + tag + outer + label;
                }
            }
            """.trimIndent(),
        )
        val classesDir = tempDir.resolve("nested-java-classes")
        Files.createDirectories(classesDir)
        compileJava(javaSource, classesDir, outputJar)
    }

    @Test
    fun `translates typealiases generics arrays and function types`() {
        val sourceRoot = tempDir.resolve("generics-src")
        val sourceDir = sourceRoot.resolve("skel")
        Files.createDirectories(sourceDir)
        Files.writeString(
            sourceDir.resolve("Generics.kt"),
            """
            package skel

            typealias Names = List<String>
            typealias MaybeString = String?
            typealias Mapper<T> = (T) -> Int

            class Box<T : Number>(val value: T) {
                fun value(): T = value
                fun identity(item: T): T = item
                fun nullableArray(items: Array<String>?): Array<String?>? = items
                fun arrayOfInts(items: Array<Int>): IntArray = IntArray(items.size)
                fun nullableNumbers(items: Array<Int>?): Array<Int>? = items
                fun mapOfLists(input: Map<String, List<Int>>): Map<String, List<Int?>> = input
                fun names(value: Names): MaybeString = null
                fun mapper(function: Mapper<String>): Int = function("x")
                fun apply(function: (String) -> Int): Int = function("x")
                fun nullableInt(value: Int?): Int? = value
            }

            fun <T> genericIdentity(value: T): T = value
            """.trimIndent(),
        )
        val outputJar = tempDir.resolve("generics.jar")
        KotlinDeclarationSkeletonGenerator.generate(kotlinCompilerSpec(sourceRoot), outputJar)
        val metadata = inspectJar(outputJar)
        val members = metadata.members

        val classSignature = metadata.classSignatures["skel/Box"]
        assertNotNull(classSignature, "expected generic class signature for Box")
        assertTrue(classSignature!!.contains("<T:Ljava/lang/Number;>"), "unexpected Box class signature: $classSignature")
        assertEquals(
            "(TT;)V",
            metadata.memberSignatures["method:skel/Box#<init>(Ljava/lang/Number;)V"],
        )
        assertEquals(
            "()TT;",
            metadata.memberSignatures["method:skel/Box#getValue()Ljava/lang/Number;"],
        )
        assertEquals(
            "(TT;)TT;",
            metadata.memberSignatures["method:skel/Box#identity(Ljava/lang/Number;)Ljava/lang/Number;"],
        )
        assertTrue(
            members.containsKey("method:skel/Box#nullableArray([Ljava/lang/String;)[Ljava/lang/String;")
        )
        assertTrue(
            "0:${KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE}" in
                members.getValue("method:skel/Box#nullableArray([Ljava/lang/String;)[Ljava/lang/String;")
        )
        assertTrue(
            KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE in
                members.getValue("method:skel/Box#nullableArray([Ljava/lang/String;)[Ljava/lang/String;")
        )
        assertTrue(members.containsKey("method:skel/Box#arrayOfInts([Ljava/lang/Integer;)[I"))
        assertTrue(members.containsKey("method:skel/Box#nullableNumbers([Ljava/lang/Integer;)[Ljava/lang/Integer;"))
        val nullableNumbersAnnotations = members.getValue("method:skel/Box#nullableNumbers([Ljava/lang/Integer;)[Ljava/lang/Integer;")
        assertTrue("0:${KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE}" in nullableNumbersAnnotations)
        assertTrue(KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE in nullableNumbersAnnotations)

        val mapSignature = metadata.memberSignatures["method:skel/Box#mapOfLists(Ljava/util/Map;)Ljava/util/Map;"]
        assertNotNull(mapSignature, "expected generic signature for mapOfLists")
        assertTrue(mapSignature!!.contains("Ljava/util/Map<Ljava/lang/String;Ljava/util/List<Ljava/lang/Integer;>;>;"), "unexpected Map signature: $mapSignature")

        val namesSignature = metadata.memberSignatures["method:skel/Box#names(Ljava/util/List;)Ljava/lang/String;"]
        assertEquals("(Ljava/util/List<Ljava/lang/String;>;)Ljava/lang/String;", namesSignature)
        assertTrue(
            KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE in
                members.getValue("method:skel/Box#names(Ljava/util/List;)Ljava/lang/String;")
        )

        val mapperSignature = metadata.memberSignatures["method:skel/Box#mapper(Lkotlin/jvm/functions/Function1;)I"]
        assertEquals("(Lkotlin/jvm/functions/Function1<Ljava/lang/String;Ljava/lang/Integer;>;)I", mapperSignature)
        val applySignature = metadata.memberSignatures["method:skel/Box#apply(Lkotlin/jvm/functions/Function1;)I"]
        assertEquals("(Lkotlin/jvm/functions/Function1<Ljava/lang/String;Ljava/lang/Integer;>;)I", applySignature)

        assertTrue(members.containsKey("method:skel/Box#nullableInt(Ljava/lang/Integer;)Ljava/lang/Integer;"))
        val nullableIntAnnotations = members.getValue("method:skel/Box#nullableInt(Ljava/lang/Integer;)Ljava/lang/Integer;")
        assertTrue("0:${KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE}" in nullableIntAnnotations)
        assertTrue(KotlinDeclarationSkeletonGenerator.JETBRAINS_NULLABLE in nullableIntAnnotations)

        assertEquals(
            "<T:Ljava/lang/Object;>(TT;)TT;",
            metadata.memberSignatures["method:skel/GenericsKt#genericIdentity(Ljava/lang/Object;)Ljava/lang/Object;"],
        )

        val javaDir = tempDir.resolve("generics-java/use")
        Files.createDirectories(javaDir)
        val javaSource = javaDir.resolve("UseGenerics.java")
        Files.writeString(
            javaSource,
            """
            package use;

            import skel.Box;
            import skel.GenericsKt;
            import java.util.ArrayList;
            import java.util.HashMap;
            import java.util.List;
            import java.util.Map;

            public class UseGenerics {
                public String run() {
                    Box<Integer> box = new Box<>(1);
                    Integer value = box.getValue();
                    Integer identity = box.identity(2);
                    String[] nullableArray = box.nullableArray(null);
                    String[] nullableArray2 = box.nullableArray(new String[]{"a"});
                    int[] ints = box.arrayOfInts(new Integer[]{1});
                    Integer[] numbers = box.nullableNumbers(new Integer[]{1});
                    Map<String, List<Integer>> map = box.mapOfLists(new HashMap<String, List<Integer>>());
                    String names = box.names(new ArrayList<String>());
                    int mapped = box.mapper(s -> s.length());
                    int applied = box.apply(s -> s.length());
                    Integer nullableInt = box.nullableInt(null);
                    String generic = GenericsKt.genericIdentity("x");
                    Integer genericInt = GenericsKt.genericIdentity(1);
                    return "" + value + identity + nullableArray + nullableArray2 + ints.length
                        + numbers + map + names + mapped + applied + nullableInt + generic + genericInt;
                }
            }
            """.trimIndent(),
        )
        val classesDir = tempDir.resolve("generics-java-classes")
        Files.createDirectories(classesDir)
        compileJava(javaSource, classesDir, outputJar)
    }

    private fun kotlinCompilerSpec(sourceRoot: Path): KotlinCompilerSpec {
        val kotlinStdLibPath = Path.of(
            CharRange::class.java.protectionDomain.codeSource.location.toURI()
        )
        return KotlinCompilerSpec(
            srcPath = sourceRoot,
            classpath = emptyList(),
            jdkHome = Path.of(System.getProperty("java.home")),
            kotlinStdLibPath = kotlinStdLibPath,
            disableCompilerLog = true,
        )
    }

    private fun compileJava(javaSource: Path, classesDir: Path, outputJar: Path) {
        val javac = ToolProvider.getSystemJavaCompiler() ?: error("JDK compiler is required")
        val kotlinStdlib = Path.of(
            CharRange::class.java.protectionDomain.codeSource.location.toURI()
        ).toString()
        val annotations = Path.of(
            org.jetbrains.annotations.Nullable::class.java.protectionDomain.codeSource.location.toURI()
        ).toString()
        val classpath = listOf(outputJar.toString(), annotations, kotlinStdlib)
            .joinToString(java.io.File.pathSeparator)
        val diagnostics = DiagnosticCollector<javax.tools.JavaFileObject>()
        val fileManager: javax.tools.StandardJavaFileManager =
            javac.getStandardFileManager(diagnostics, null, null)
        val units: Iterable<javax.tools.JavaFileObject> =
            fileManager.getJavaFileObjectsFromFiles(listOf(javaSource.toFile()))
        val task: javax.tools.JavaCompiler.CompilationTask = javac.getTask(
            null,
            fileManager,
            diagnostics,
            listOf("-cp", classpath, "-d", classesDir.toString()),
            null,
            units,
        )
        assertTrue(
            task.call(),
            "javac should compile Java against the Kotlin declaration skeleton:\n" +
                diagnostics.diagnostics.joinToString("\n"),
        )
    }

    private fun assertMemberAnnotation(
        members: Map<String, List<String>>,
        owner: String,
        name: String,
        descriptor: String,
        expectedAnnotation: String?,
    ) {
        val key = "method:$owner#$name$descriptor"
        val annotations = members[key] ?: error("missing skeleton method $key; present keys=${members.keys}")
        if (expectedAnnotation == null) {
            assertTrue(annotations.isEmpty(), "unexpected annotation on $key: $annotations")
        } else {
            assertTrue(expectedAnnotation in annotations, "expected $expectedAnnotation on $key; got $annotations")
        }
    }

    private fun assertFieldAnnotation(
        members: Map<String, List<String>>,
        owner: String,
        name: String,
        descriptor: String,
        expectedAnnotation: String?,
    ) {
        val key = "field:$owner#$name$descriptor"
        val annotations = members[key] ?: error("missing skeleton field $key; present keys=${members.keys}")
        if (expectedAnnotation == null) {
            assertTrue(annotations.isEmpty(), "unexpected annotation on $key: $annotations")
        } else {
            assertTrue(expectedAnnotation in annotations, "expected $expectedAnnotation on $key; got $annotations")
        }
    }

    private data class InnerClassInfo(
        val name: String,
        val outerName: String?,
        val innerName: String?,
        val access: Int,
    )

    private data class JarMetadata(
        val members: Map<String, List<String>>,
        val classSignatures: Map<String, String>,
        val memberSignatures: Map<String, String>,
        val innerClasses: Map<String, List<InnerClassInfo>>,
    )

    private fun inspectJar(jarPath: Path): JarMetadata {
        val members = LinkedHashMap<String, MutableList<String>>()
        val classSignatures = LinkedHashMap<String, String>()
        val memberSignatures = LinkedHashMap<String, String>()
        val innerClasses = LinkedHashMap<String, MutableList<InnerClassInfo>>()
        JarFile(jarPath.toFile()).use { jar ->
            for (entry in jar.entries().toList().filter { it.name.endsWith(".class") }) {
                val bytes = jar.getInputStream(entry).use { it.readAllBytes() }
                ClassReader(bytes).accept(
                    object : ClassVisitor(Opcodes.ASM9) {
                        private var owner = ""

                        override fun visit(
                            version: Int,
                            access: Int,
                            name: String,
                            signature: String?,
                            superName: String?,
                            interfaces: Array<out String>?,
                        ) {
                            owner = name
                            if (signature != null) classSignatures[name] = signature
                        }

                        override fun visitInnerClass(
                            name: String,
                            outerName: String?,
                            innerName: String?,
                            access: Int,
                        ) {
                            innerClasses.getOrPut(owner) { ArrayList() } +=
                                InnerClassInfo(name, outerName, innerName, access)
                        }

                        override fun visitMethod(
                            access: Int,
                            name: String,
                            descriptor: String,
                            signature: String?,
                            exceptions: Array<out String>?,
                        ): MethodVisitor {
                            val key = "method:$owner#$name$descriptor"
                            val annotations = members.getOrPut(key) { ArrayList() }
                            if (signature != null) memberSignatures[key] = signature
                            return object : MethodVisitor(Opcodes.ASM9) {
                                override fun visitAnnotation(
                                    descriptor: String,
                                    visible: Boolean,
                                ): AnnotationVisitor? {
                                    annotations += descriptor
                                    return null
                                }

                                override fun visitParameterAnnotation(
                                    parameter: Int,
                                    descriptor: String,
                                    visible: Boolean,
                                ): AnnotationVisitor? {
                                    annotations += "$parameter:$descriptor"
                                    return null
                                }
                            }
                        }

                        override fun visitField(
                            access: Int,
                            name: String,
                            descriptor: String,
                            signature: String?,
                            value: Any?,
                        ): FieldVisitor {
                            val key = "field:$owner#$name$descriptor"
                            val annotations = members.getOrPut(key) { ArrayList() }
                            if (signature != null) memberSignatures[key] = signature
                            return object : FieldVisitor(Opcodes.ASM9) {
                                override fun visitAnnotation(
                                    descriptor: String,
                                    visible: Boolean,
                                ): AnnotationVisitor? {
                                    annotations += descriptor
                                    return null
                                }
                            }
                        }
                    },
                    0,
                )
            }
        }
        return JarMetadata(
            members = members,
            classSignatures = classSignatures,
            memberSignatures = memberSignatures,
            innerClasses = innerClasses,
        )
    }
}
