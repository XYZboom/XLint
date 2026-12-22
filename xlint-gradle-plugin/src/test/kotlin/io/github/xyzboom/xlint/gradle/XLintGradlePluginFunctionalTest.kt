package io.github.xyzboom.xlint.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class XLintGradlePluginFunctionalTest {
    @TempDir
    lateinit var projectDir: File

    @Test
    fun xlintCheckRunsXlintInSeparateJvmAndWritesReport() {
        File(projectDir, "settings.gradle.kts").writeText(
            """
            rootProject.name = "xlint-plugin-sample"
            """.trimIndent()
        )
        val runnerShadowJar = System.getProperty("xlint.runner.shadowJar")
            ?: error("xlint.runner.shadowJar system property is missing")
        // Publish the runner shadow jar into a local Maven repository so the
        // plugin resolves its default io.github.xyzboom:xlint-runner
        // dependency exactly as a published plugin would. The sample project
        // does not configure or download a jar manually.
        val runnerVersion = "1.0-SNAPSHOT"
        val repoDir = File(projectDir, "repo")
        val artifactDir = File(
            repoDir,
            "io/github/xyzboom/xlint-runner/$runnerVersion",
        ).apply { mkdirs() }
        File(runnerShadowJar).copyTo(
            File(artifactDir, "xlint-runner-$runnerVersion.jar"),
            overwrite = true,
        )
        File(artifactDir, "xlint-runner-$runnerVersion.pom").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>io.github.xyzboom</groupId>
              <artifactId>xlint-runner</artifactId>
              <version>$runnerVersion</version>
              <packaging>jar</packaging>
            </project>
            """.trimIndent()
        )
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("java")
                id("io.github.xyzboom.xlint")
            }

            repositories {
                maven { url = uri("${repoDir.absolutePath.replace("\\", "/")}") }
            }

            xlint {
                confidenceLevel.set("EXTREMELY_LOW")
                report {
                    json.set(true)
                    html.set(true)
                }
            }
            """.trimIndent()
        )
        File(projectDir, "src/main/java/sample/JavaLib.java").apply {
            parentFile.mkdirs()
            writeText(
                """
                package sample;

                public class JavaLib {
                    public String getName() {
                        return null;
                    }
                }
                """.trimIndent()
            )
        }
        File(projectDir, "src/main/kotlin/Usage.kt").apply {
            parentFile.mkdirs()
            writeText(
                """
                import sample.JavaLib

                fun readName(lib: JavaLib): String = lib.name!!
                """.trimIndent()
            )
        }

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("xlintCheck", "--stacktrace")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":xlintCheck")?.outcome)
        val reportDir = File(projectDir, "build/reports/xlint")
        assertTrue(reportDir.isDirectory, "XLint report directory should exist")
        assertTrue(
            reportDir.listFiles().orEmpty().any { it.name.startsWith("result_") && it.extension == "json" },
            "XLint should write a JSON report",
        )
        assertTrue(
            reportDir.walkTopDown().any { it.isFile && it.name == "report.html" },
            "XLint should write an HTML report when enabled",
        )
        assertEquals(
            TaskOutcome.SUCCESS,
            result.task(":nullAwayLibraryModels")?.outcome,
        )
        assertTrue(
            File(projectDir, "build/nullaway-annotator/library-models-stub.jar").isFile,
            "automatic JDK/library model stub jar should be generated",
        )
        assertTrue(
            result.output.contains("XLint stub classpath:"),
            "runner should report stub classpath construction; output:\n${result.output}",
        )
        assertTrue(
            result.output.contains("Missing Nullability Annotation On Java"),
            "xlintCheck should print issue diagnostics to the Gradle output",
        )
        assertTrue(
            result.output.contains("Non-Null Assertion On Platform Type"),
            "unannotated platform type should keep the platform assertion diagnostic; output:\n${result.output}",
        )
    }

    @Test
    fun xlintCheckHandlesSmallMultiModuleProject() {
        File(projectDir, "settings.gradle").writeText(
            """
            rootProject.name = 'xlint-multi-module-sample'
            include ':lib', ':app'
            """.trimIndent()
        )
        val repoDir = publishRunnerRepo(projectDir)
        File(projectDir, "build.gradle").writeText(
            """
            plugins {
                id 'java'
                id 'io.github.xyzboom.xlint'
            }

            repositories {
                maven { url = uri('${repoDir.absolutePath.replace("\\", "/")}') }
            }

            subprojects {
                apply plugin: 'java'
            }

            xlint {
                confidenceLevel.set('EXTREMELY_LOW')
                report {
                    json.set(true)
                }
            }
            """.trimIndent()
        )
        File(projectDir, "lib/src/main/java/lib/Lib.java").apply {
            parentFile.mkdirs()
            writeText(
                """
                package lib;

                public class Lib {
                    public String getName() {
                        return "fixture";
                    }
                }
                """.trimIndent()
            )
        }
        File(projectDir, "app/build.gradle").apply {
            parentFile.mkdirs()
            writeText(
                """
                dependencies {
                    implementation project(':lib')
                }
                """.trimIndent()
            )
        }
        File(projectDir, "app/src/main/kotlin/Usage.kt").apply {
            parentFile.mkdirs()
            writeText(
                """
                import lib.Lib

                fun readName(lib: Lib): String = lib.name!!
                """.trimIndent()
            )
        }

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("xlintCheck", "--stacktrace")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":xlintCheck")?.outcome)
        assertTrue(
            result.output.contains("Non-Null Assertion On Platform Type") ||
                result.output.contains("Missing Nullability Annotation On Java"),
            "multi-module sources should be analyzed; output:\n${result.output}",
        )
        val runConfig = File(projectDir, "build/xlint/xlint-run.json").readText()
        assertTrue(runConfig.contains("lib/src/main/java"), "lib Java source dir should be analyzed")
        assertTrue(runConfig.contains("app/src/main/kotlin"), "app Kotlin source dir should be analyzed")
    }

    @Test
    fun xlintCheckSupportsAndroidSourceSets() {
        File(projectDir, "settings.gradle").writeText(
            """
            rootProject.name = 'xlint-plugin-android-sample'
            """.trimIndent()
        )
        val repoDir = publishRunnerRepo(projectDir)
        File(projectDir, "build.gradle").writeText(
            """
            plugins {
                id 'io.github.xyzboom.xlint'
            }

            repositories {
                maven { url = uri('${repoDir.absolutePath.replace("\\", "/")}') }
            }

            class FakeDirSet {
                Set<File> dirs
                Set<File> getSrcDirs() { dirs }
            }

            class FakeSourceSet {
                String name
                FakeDirSet java
                FakeDirSet kotlin
                String getName() { name }
                FakeDirSet getJava() { java }
                FakeDirSet getKotlin() { kotlin }
            }

            class FakeSourceSets {
                Map<String, FakeSourceSet> sets
                FakeSourceSet findByName(String n) { sets[n] }
            }

            class FakeAndroid {
                FakeSourceSets sourceSets
                List<File> bootClasspath = []
                FakeSourceSets getSourceSets() { sourceSets }
                List<File> getBootClasspath() { bootClasspath }
            }

            def projectDirFile = project.projectDir
            def mainSet = new FakeSourceSet(
                name: 'main',
                java: new FakeDirSet(dirs: [new File(projectDirFile, 'src/main/java')] as Set),
                kotlin: new FakeDirSet(dirs: [new File(projectDirFile, 'src/main/kotlin')] as Set),
            )
            extensions.add(
                'android',
                new FakeAndroid(sourceSets: new FakeSourceSets(sets: [main: mainSet])),
            )

            configurations {
                debugCompileClasspath
                debugRuntimeClasspath
            }

            xlint {
                confidenceLevel.set('EXTREMELY_LOW')
                report {
                    json.set(true)
                }
            }
            """.trimIndent()
        )
        File(projectDir, "src/main/java/sample/JavaLib.java").apply {
            parentFile.mkdirs()
            writeText(
                """
                package sample;

                public class JavaLib {
                    public String getName() {
                        return "fixture";
                    }
                }
                """.trimIndent()
            )
        }
        File(projectDir, "src/main/kotlin/Usage.kt").apply {
            parentFile.mkdirs()
            writeText(
                """
                import sample.JavaLib

                fun read(lib: JavaLib): String = lib.name!!
                """.trimIndent()
            )
        }

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("xlintCheck", "--stacktrace")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":xlintCheck")?.outcome)
        assertTrue(
            result.output.contains("Non-Null Assertion On Platform Type") ||
                result.output.contains("Missing Nullability Annotation On Java"),
            "Android source-set files should be analyzed",
        )
        val runConfig = File(projectDir, "build/xlint/xlint-run.json").readText()
        assertTrue(runConfig.contains("src/main/java"), "Android Java source dir should be passed to XLint")
        assertTrue(runConfig.contains("src/main/kotlin"), "Android Kotlin source dir should be passed to XLint")
    }

    @Test
    fun xlintCheckPrintsConsoleDiagnosticsByDefaultWithoutWritingJsonReport() {
        File(projectDir, "settings.gradle.kts").writeText(
            """
            rootProject.name = "xlint-plugin-console-sample"
            """.trimIndent()
        )
        val runnerShadowJar = System.getProperty("xlint.runner.shadowJar")
            ?: error("xlint.runner.shadowJar system property is missing")
        val runnerVersion = "1.0-SNAPSHOT"
        val repoDir = File(projectDir, "repo")
        val artifactDir = File(
            repoDir,
            "io/github/xyzboom/xlint-runner/$runnerVersion",
        ).apply { mkdirs() }
        File(runnerShadowJar).copyTo(
            File(artifactDir, "xlint-runner-$runnerVersion.jar"),
            overwrite = true,
        )
        File(artifactDir, "xlint-runner-$runnerVersion.pom").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>io.github.xyzboom</groupId>
              <artifactId>xlint-runner</artifactId>
              <version>$runnerVersion</version>
              <packaging>jar</packaging>
            </project>
            """.trimIndent()
        )
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("java")
                id("io.github.xyzboom.xlint")
            }

            repositories {
                maven { url = uri("${repoDir.absolutePath.replace("\\", "/")}") }
            }
            """.trimIndent()
        )
        File(projectDir, "src/main/java/sample/JavaLib.java").apply {
            parentFile.mkdirs()
            writeText(
                """
                package sample;

                public class JavaLib {
                    public String getName() {
                        return "fixture";
                    }
                }
                """.trimIndent()
            )
        }

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("xlintCheck", "--stacktrace")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":xlintCheck")?.outcome)
        assertTrue(
            result.output.contains("Missing Nullability Annotation On Java"),
            "xlintCheck should print diagnostics by default",
        )
        assertTrue(
            !File(projectDir, "build/reports/xlint").exists(),
            "no report directory should be created unless jsonReport is enabled",
        )
    }

    @Test
    fun xlintCheckAnalyzesOnlyIncludedFiles() {
        File(projectDir, "settings.gradle.kts").writeText(
            """
            rootProject.name = "xlint-plugin-include-files-sample"
            """.trimIndent()
        )
        val repoDir = publishRunnerRepo(projectDir)
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("java")
                id("io.github.xyzboom.xlint")
            }

            repositories {
                maven { url = uri("${repoDir.absolutePath.replace("\\", "/")}") }
            }

            xlint {
                includeFiles.add("src/main/kotlin/UsageA.kt")
                confidenceLevel.set("EXTREMELY_LOW")
            }
            """.trimIndent()
        )
        File(projectDir, "src/main/java/sample/JavaLib.java").apply {
            parentFile.mkdirs()
            writeText(
                """
                package sample;

                public class JavaLib {
                    public String getName() {
                        return "fixture";
                    }
                }
                """.trimIndent()
            )
        }
        for (name in listOf("UsageA", "UsageB")) {
            File(projectDir, "src/main/kotlin/$name.kt").apply {
                parentFile.mkdirs()
                writeText(
                    """
                    import sample.JavaLib

                    fun read$name(lib: JavaLib): String = lib.name!!
                    """.trimIndent()
                )
            }
        }

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("xlintCheck", "--stacktrace")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":xlintCheck")?.outcome)
        assertTrue(
            result.output.contains("UsageA.kt"),
            "included file diagnostics should be printed",
        )
        assertTrue(
            !result.output.contains("UsageB.kt"),
            "non-included file diagnostics must be suppressed",
        )
        assertTrue(
            result.output.contains("Non-Null Assertion On Platform Type"),
            "the included file issue should be reported",
        )
    }

    @Test
    fun xlintCheckFailsWhenIncludedFileDoesNotExist() {
        File(projectDir, "settings.gradle.kts").writeText(
            """
            rootProject.name = "xlint-plugin-missing-include-file-sample"
            """.trimIndent()
        )
        val repoDir = publishRunnerRepo(projectDir)
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("java")
                id("io.github.xyzboom.xlint")
            }

            repositories {
                maven { url = uri("${repoDir.absolutePath.replace("\\", "/")}") }
            }

            xlint {
                includeFiles.add("src/main/kotlin/Missing.kt")
            }
            """.trimIndent()
        )
        File(projectDir, "src/main/kotlin/Usage.kt").apply {
            parentFile.mkdirs()
            writeText("fun usage() = Unit")
        }

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("xlintCheck", "--stacktrace")
            .buildAndFail()

        assertTrue(
            result.output.contains("Included file does not exist or is not a regular file"),
            "missing include file should fail with a clear error",
        )
        assertTrue(result.output.contains("src/main/kotlin/Missing.kt"))
    }

    @Test
    fun nullAwayKotlinSkeletonGeneratesMixedProjectSkeleton() {
        File(projectDir, "settings.gradle.kts").writeText(
            """
            rootProject.name = "xlint-mixed-skeleton-sample"
            """.trimIndent()
        )
        val repoDir = publishRunnerRepo(projectDir)
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("java")
                id("io.github.xyzboom.xlint")
            }

            repositories {
                maven { url = uri("${repoDir.absolutePath.replace("\\", "/")}") }
            }
            """.trimIndent()
        )
        File(projectDir, "src/main/java/sample/JavaLib.java").apply {
            parentFile.mkdirs()
            writeText(
                """
                package sample;

                public class JavaLib {
                    public String getName() { return "fixture"; }
                }
                """.trimIndent()
            )
        }
        File(projectDir, "src/main/kotlin/skel/Usage.kt").apply {
            parentFile.mkdirs()
            writeText(
                """
                package skel

                import sample.JavaLib

                class Greeter(val name: String?) {
                    fun accept(lib: JavaLib): String? = lib.name
                }
                """.trimIndent()
            )
        }

        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("nullAwayKotlinSkeleton", "--stacktrace")
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":nullAwayKotlinSkeleton")?.outcome)
        val skeletonJar = File(
            projectDir,
            "build/nullaway-annotator/kotlin-skeleton/skeleton.jar",
        )
        assertTrue(skeletonJar.isFile, "mixed Kotlin/Java project should generate a skeleton jar")
        java.util.jar.JarFile(skeletonJar).use { jar ->
            assertTrue(
                jar.getEntry("skel/Greeter.class") != null,
                "Kotlin class should be present in the skeleton jar",
            )
        }
    }

    @Test
    fun xlintCheckHonorsDisabledAndEnabledProcessors() {
        File(projectDir, "settings.gradle.kts").writeText(
            """
            rootProject.name = "xlint-processor-selection-sample"
            """.trimIndent()
        )
        val repoDir = publishRunnerRepo(projectDir)
        fun writeBuildConfiguration(selectionBlock: String) {
            File(projectDir, "build.gradle.kts").writeText(
                """
                plugins {
                    id("java")
                    id("io.github.xyzboom.xlint")
                }

                repositories {
                    maven { url = uri("${repoDir.absolutePath.replace("\\", "/")}") }
                }

                xlint {
                    confidenceLevel.set("EXTREMELY_LOW")
                    nullAwayAnnotator.enabled.set(false)
                    $selectionBlock
                }
                """.trimIndent()
            )
        }
        File(projectDir, "src/main/kotlin/Usage.kt").apply {
            parentFile.mkdirs()
            writeText(
                """
                package sample

                import java.io.File

                fun ok(): Int {
                    return 1
                }
                """.trimIndent()
            )
        }

        writeBuildConfiguration("""disabledProcessors.set(listOf("UnUsedImportProcessor"))""")
        val disabledResult = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("xlintCheck", "--rerun-tasks", "--stacktrace")
            .build()
        assertEquals(TaskOutcome.SUCCESS, disabledResult.task(":xlintCheck")?.outcome)
        assertTrue(
            !disabledResult.output.contains("Unused Import"),
            "disabled processor must not emit issues; output:\n${disabledResult.output}",
        )

        writeBuildConfiguration("""enabledProcessors.set(listOf("UnUsedImportProcessor"))""")
        val enabledResult = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withArguments("xlintCheck", "--rerun-tasks", "--stacktrace")
            .build()
        assertEquals(TaskOutcome.SUCCESS, enabledResult.task(":xlintCheck")?.outcome)
        assertTrue(
            enabledResult.output.contains("Unused Import"),
            "allow-listed processor should run; output:\n${enabledResult.output}",
        )
    }

    private fun publishRunnerRepo(projectDir: File): File {
        val runnerShadowJar = System.getProperty("xlint.runner.shadowJar")
            ?: error("xlint.runner.shadowJar system property is missing")
        val runnerVersion = "1.0-SNAPSHOT"
        val repoDir = File(projectDir, "repo")
        val artifactDir = File(
            repoDir,
            "io/github/xyzboom/xlint-runner/$runnerVersion",
        ).apply { mkdirs() }
        File(runnerShadowJar).copyTo(
            File(artifactDir, "xlint-runner-$runnerVersion.jar"),
            overwrite = true,
        )
        File(artifactDir, "xlint-runner-$runnerVersion.pom").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>io.github.xyzboom</groupId>
              <artifactId>xlint-runner</artifactId>
              <version>$runnerVersion</version>
              <packaging>jar</packaging>
            </project>
            """.trimIndent()
        )
        return repoDir
    }
    @Test
    fun fullStubPipelineReplacesDependencyEntriesAndPassesAnnotationsToKaa() {
        File(projectDir, "settings.gradle.kts").writeText(
            """
            rootProject.name = "xlint-full-stub-sample"
            """.trimIndent()
        )
        val repoDir = publishRunnerRepo(projectDir)
        val libSrc = File(projectDir, "libsrc/lib/Lib.java")
        libSrc.parentFile.mkdirs()
        libSrc.writeText(
            """
            package lib;

            public class Lib {
                public String nullable() { return null; }
                public String nonNull() { return "ok"; }
            }
            """.trimIndent()
        )
        val libClasses = File(projectDir, "lib-classes")
        libClasses.mkdirs()
        val javac = javax.tools.ToolProvider.getSystemJavaCompiler() ?: error("JDK compiler is required")
        assertEquals(0, javac.run(null, null, null, "-d", libClasses.absolutePath, libSrc.absolutePath))
        val libsDir = File(projectDir, "libs").apply { mkdirs() }
        val libJar = File(libsDir, "lib.jar")
        java.util.jar.JarOutputStream(libJar.outputStream()).use { out ->
            libClasses.walkTopDown().filter { it.isFile }.forEach { file ->
                out.putNextEntry(
                    java.util.jar.JarEntry(
                        libClasses.toPath().relativize(file.toPath()).toString().replace('\\', '/')
                    )
                )
                file.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        val stubJar = File(projectDir, "lib-stub.jar")
        writeAnnotatedStubJar(stubJar, "lib/Lib", "nullable", "()Ljava/lang/String;", "Lorg/jspecify/annotations/Nullable;")
        val cacheDir = File(projectDir, "overlay-cache")
        File(projectDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("java")
                id("io.github.xyzboom.xlint")
            }

            repositories {
                maven { url = uri("${repoDir.absolutePath.replace("\\", "/")}") }
            }

            dependencies {
                implementation(files("libs/lib.jar"))
            }

            xlint {
                confidenceLevel.set("EXTREMELY_LOW")
                nullAwayAnnotator.enabled.set(false)
                nullAwayAnnotator.libraryStubs.from(files("lib-stub.jar"))
            }
            """.trimIndent()
        )
        File(projectDir, "src/main/kotlin/Usage.kt").apply {
            parentFile.mkdirs()
            writeText(
                """
                import lib.Lib

                fun useNullable(lib: Lib): String = lib.nullable()!!
                """.trimIndent()
            )
        }
        val result = GradleRunner.create()
            .withProjectDir(projectDir)
            .withPluginClasspath()
            .withEnvironment(
                System.getenv() + mapOf("XLINT_OVERLAY_CACHE_DIR" to cacheDir.absolutePath)
            )
            .withArguments("xlintCheck", "--stacktrace")
            .build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":xlintCheck")?.outcome)
        assertTrue(
            result.output.contains("1/1 entries stubbed"),
            "every direct dependency classpath entry must be replaced by a stub; output:\n${result.output}",
        )
        assertTrue(
            result.output.contains("Non-Null Assertion On Nullable Type"),
            "KAA should read the nullable stub type; output:\n${result.output}",
        )
        assertTrue(
            !result.output.contains("Non-Null Assertion On Platform Type"),
            "stub annotation must remove platform type; output:\n${result.output}",
        )
        val manifest = File(projectDir, "build/reports/xlint-kaa-input-manifest.json")
        assertTrue(manifest.isFile, "KAA input manifest should be emitted: ${manifest.absolutePath}")
        assertTrue(manifest.readText().contains("lib/Lib"), "manifest should list stub owners")
    }

    private fun writeAnnotatedStubJar(
        jar: File,
        owner: String,
        methodName: String,
        descriptor: String,
        annotation: String,
    ) {
        val cw = org.objectweb.asm.ClassWriter(0)
        cw.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC, owner, null, "java/lang/Object", null)
        for (name in listOf(methodName, "nonNull")) {
            val mv = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC, name, descriptor, null, null)
            mv.visitCode()
            mv.visitInsn(org.objectweb.asm.Opcodes.ACONST_NULL)
            mv.visitInsn(org.objectweb.asm.Opcodes.ARETURN)
            mv.visitMaxs(1, 1)
            if (name == methodName) {
                mv.visitTypeAnnotation(
                    org.objectweb.asm.TypeReference.newTypeReference(
                        org.objectweb.asm.TypeReference.METHOD_RETURN
                    ).value,
                    null,
                    annotation,
                    true,
                )?.visitEnd()
            }
            mv.visitEnd()
        }
        cw.visitEnd()
        java.util.jar.JarOutputStream(jar.outputStream()).use { out ->
            val entry = java.util.jar.JarEntry("$owner.class")
            entry.time = 0L
            out.putNextEntry(entry)
            out.write(cw.toByteArray())
            out.closeEntry()
        }
    }

}
