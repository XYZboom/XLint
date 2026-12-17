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
        // plugin resolves its default com.github.tnoalex:xlint-gradle-runner
        // dependency exactly as a published plugin would. The sample project
        // does not configure or download a jar manually.
        val runnerVersion = "1.0-SNAPSHOT"
        val repoDir = File(projectDir, "repo")
        val artifactDir = File(
            repoDir,
            "com/github/tnoalex/xlint-gradle-runner/$runnerVersion",
        ).apply { mkdirs() }
        File(runnerShadowJar).copyTo(
            File(artifactDir, "xlint-gradle-runner-$runnerVersion.jar"),
            overwrite = true,
        )
        File(artifactDir, "xlint-gradle-runner-$runnerVersion.pom").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>com.github.tnoalex</groupId>
              <artifactId>xlint-gradle-runner</artifactId>
              <version>$runnerVersion</version>
              <packaging>jar</packaging>
            </project>
            """.trimIndent()
        )
        File(projectDir, "fixture-snapshot.json").writeText(
            """
            {
              "protocolVersion": "0.1",
              "facts": [
                {
                  "subject": {
                    "language": "java",
                    "kind": "method",
                    "owner": "sample/JavaLib",
                    "name": "getName",
                    "descriptor": "()Ljava/lang/String;"
                  },
                  "element": {"kind": "return"},
                  "property": "nullability",
                  "value": "nullable"
                }
              ]
            }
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

            val analyzerOutput = layout.buildDirectory.dir("analyzer-output")
            val analyzerInput = layout.projectDirectory.file("fixture-snapshot.json")
            tasks.register("externalAnalyzer") {
                inputs.file(analyzerInput)
                outputs.file(analyzerOutput.map { it.file("snapshot.json") })
                doLast {
                    val file = analyzerOutput.get().file("snapshot.json").asFile
                    file.parentFile.mkdirs()
                    file.writeText(analyzerInput.asFile.readText())
                }
            }

            xlint {
                externalAnalyzers {
                    register("external") {
                        taskName.set("externalAnalyzer")
                        outputFiles.from(analyzerOutput.map { it.file("snapshot.json") })
                        scope.set("source")
                        backendId.set("nullaway")
                        backendOptions.put("file", "{output}")
                    }
                }
                nullabilityBackends.put("jar", "jar-infer")
                nullabilityBackendOptions.put(
                    "jar:cacheDir",
                    layout.buildDirectory.dir("xlint-jar-infer-cache").get().asFile.absolutePath
                )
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
        assertTrue(
            File(projectDir, "build/analyzer-output/snapshot.json").isFile,
            "external analyzer task should run before xlintCheck",
        )
        assertEquals(
            TaskOutcome.SUCCESS,
            result.task(":nullAwayLibraryModels")?.outcome,
        )
        assertTrue(
            File(projectDir, "build/nullaway-annotator/library-models.json").isFile,
            "automatic JDK/library model snapshot should be generated",
        )
        assertTrue(
            !result.output.contains("Unknown nullability backend"),
            "nullaway backend should be available in the Gradle runner",
        )
        assertTrue(
            result.output.contains("Missing Nullability Annotation On Java"),
            "xlintCheck should print issue diagnostics to the Gradle output",
        )
        assertTrue(
            result.output.contains("Non-Null Assertion On Nullable Type"),
            "snapshot nullable fact should route the rule to the nullable assertion diagnostic",
        )
        assertTrue(
            !result.output.contains("Non-Null Assertion On Platform Type"),
            "snapshot fact should prevent the platform assertion diagnostic",
        )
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
            "com/github/tnoalex/xlint-gradle-runner/$runnerVersion",
        ).apply { mkdirs() }
        File(runnerShadowJar).copyTo(
            File(artifactDir, "xlint-gradle-runner-$runnerVersion.jar"),
            overwrite = true,
        )
        File(artifactDir, "xlint-gradle-runner-$runnerVersion.pom").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>com.github.tnoalex</groupId>
              <artifactId>xlint-gradle-runner</artifactId>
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

    private fun publishRunnerRepo(projectDir: File): File {
        val runnerShadowJar = System.getProperty("xlint.runner.shadowJar")
            ?: error("xlint.runner.shadowJar system property is missing")
        val runnerVersion = "1.0-SNAPSHOT"
        val repoDir = File(projectDir, "repo")
        val artifactDir = File(
            repoDir,
            "com/github/tnoalex/xlint-gradle-runner/$runnerVersion",
        ).apply { mkdirs() }
        File(runnerShadowJar).copyTo(
            File(artifactDir, "xlint-gradle-runner-$runnerVersion.jar"),
            overwrite = true,
        )
        File(artifactDir, "xlint-gradle-runner-$runnerVersion.pom").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>com.github.tnoalex</groupId>
              <artifactId>xlint-gradle-runner</artifactId>
              <version>$runnerVersion</version>
              <packaging>jar</packaging>
            </project>
            """.trimIndent()
        )
        return repoDir
    }
}
