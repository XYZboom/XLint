plugins {
    id("com.gradleup.shadow") version "8.3.3"
}

val intellijRegistryProperties by configurations.creating {
    isTransitive = false
}

dependencies {
    implementation(project(":xlint-core"))
    implementation(project(":xlint-formatter"))
    implementation("com.google.code.gson:gson:2.10.1")
    implementation(project(":xlint-nullability-tools"))
    runtimeOnly(project(":xlint-processor"))
    runtimeOnly(project(":xlint-jar-infer-service"))
    testImplementation("org.junit.jupiter:junit-jupiter-engine:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
    // The Kotlin Analysis API's IntelliJ component jars bundle an older misc/registry.properties
    // that lacks keys read by java-psi-impl; merge the matching util jar's registry resource only,
    // without adding util classes that duplicate the shaded IntelliJ implementation components.
    intellijRegistryProperties("com.jetbrains.intellij.platform:util:241.19416.19")
}

tasks.withType(com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar::class.java) {
    manifest {
        attributes["Main-Class"] = "com.github.tnoalex.runner.XLintRunner"
    }
    isZip64 = true
    from({ intellijRegistryProperties.files.map(::zipTree) }) {
        include("misc/registry.properties")
    }
}
