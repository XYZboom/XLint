import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.tasks.PathSensitivity

plugins {
    id("com.gradleup.shadow") version "8.3.3"
    application
}

val testGeneratorClasspath by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
    }
}

// The Kotlin Analysis API surface-components jar embeds an older misc/registry.properties
// that lacks newer IntelliJ Registry keys required by Java PSI helpers (for example
// unsound.capture.conversion.java.spec.change). Pull the matching IntelliJ util
// registry file as a resource only and let the ShadowJar AppendingTransformer merge it.
val intellijRegistryResources by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    api(project(":xlint-core"))
    runtimeOnly(project(":xlint-processor"))
    runtimeOnly(project(":xlint-jar-infer-service"))
    implementation(project(":xlint-formatter"))
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.4.20")
    implementation("com.github.ajalt.clikt:clikt:4.2.2")
    testImplementation("org.junit.jupiter:junit-jupiter-engine:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
    testImplementation("org.junit.jupiter:junit-jupiter-params:5.10.2")
    testImplementation("com.google.code.gson:gson:2.10.1")
    testImplementation(project(":xlint-issues"))
    testImplementation(project(":xlint-processor"))
    testImplementation(project(":xlint-nullability-tools"))
    testImplementation("org.jspecify:jspecify:1.0.1")
    testImplementation("org.ow2.asm:asm:9.11.1")

    testGeneratorClasspath(project(":xlint-test-generator"))
    intellijRegistryResources("com.jetbrains.intellij.platform:util:241.19416.19") {
        isTransitive = false
    }
}


tasks.processResources {
    from({ intellijRegistryResources.files.map { zipTree(it) } }) {
        include("misc/registry.properties")
    }
}

tasks.withType(ShadowJar::class.java) {
    manifest {
        attributes["Main-Class"] = "com.github.tnoalex.MainKt"
    }
    // The Analysis API surface jar and the IntelliJ util resource both ship misc/registry.properties.
    // Shadow's default duplicate handling keeps only one file; append so all Registry keys are present.
    transform(com.github.jengelman.gradle.plugins.shadow.transformers.AppendingTransformer::class.java) {
        resource = "misc/registry.properties"
    }
    isZip64 = true
}

tasks.distTar {
    enabled = false
}

tasks.distZip {
    enabled = false
}

tasks.shadowDistTar {
    enabled = false
}

tasks.shadowDistZip {
    enabled = false
}

application {
    mainClass.set("com.github.tnoalex.MainKt")
}

val testDataSourceDir = layout.projectDirectory.dir("src/test/testData")
val generatedTestSourceDir = layout.buildDirectory.dir("generated/test/kotlin")

val generateTests = tasks.register<JavaExec>("generateTests") {
    group = "Generate"
    description = "Generates JUnit 5 tests for each testData project under src/test/testData."
    mainClass.set("com.github.tnoalex.testgenerator.GenerateXLintTestsKt")
    classpath = testGeneratorClasspath
    workingDir = rootProject.projectDir
    args(
        generatedTestSourceDir.get().asFile.absolutePath,
        testDataSourceDir.asFile.absolutePath
    )
    inputs.dir(testDataSourceDir)
        .withPropertyName("testData")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(generatedTestSourceDir)
        .withPropertyName("generatedTests")
    doFirst {
        // Remove stale generated tests before regenerating.
        generatedTestSourceDir.get().asFile.deleteRecursively()
    }
}

sourceSets["test"].java.srcDir(generatedTestSourceDir)

tasks.named("compileTestKotlin") {
    dependsOn(generateTests)
    inputs.dir(generatedTestSourceDir)
        .withPropertyName("generatedTestSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

tasks.test {
    dependsOn(generateTests)
    systemProperty(
        "xlint.testData.root",
        testDataSourceDir.asFile.absolutePath
    )
    systemProperty(
        "xlint.update.test.data",
        providers.gradleProperty("xlint.update.test.data").getOrElse("false")
    )
}
