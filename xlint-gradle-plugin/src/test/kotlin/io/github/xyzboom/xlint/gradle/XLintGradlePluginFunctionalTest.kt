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
            tasks.register("externalAnalyzer") {
                outputs.file(analyzerOutput.map { it.file("facts.txt") })
                doLast {
                    val file = analyzerOutput.get().file("facts.txt").asFile
                    file.parentFile.mkdirs()
                    file.writeText("facts")
                }
            }

            xlint {
                externalAnalyzers {
                    register("external") {
                        taskName.set("externalAnalyzer")
                        outputFiles.from(analyzerOutput.map { it.file("facts.txt") })
                        scope.set("source")
                        backendId.set("source")
                        backendOptions.put("file", "{output}")
                    }
                }
                nullabilityBackends.put("jar", "jar-infer")
                nullabilityBackendOptions.put(
                    "jar:cacheDir",
                    layout.buildDirectory.dir("xlint-jar-infer-cache").get().asFile.absolutePath
                )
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

                fun readName(lib: JavaLib): String = lib.name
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
            File(projectDir, "build/analyzer-output/facts.txt").isFile,
            "external analyzer task should run before xlintCheck",
        )
        assertTrue(
            result.output.contains("Missing Nullability Annotation On Java"),
            "xlintCheck should print issue diagnostics to the Gradle output",
        )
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
}
