plugins {
    id("com.github.johnrengelman.shadow") version "8.1.1"
}

dependencies {
    implementation(project(":xlint-core"))
    implementation(project(":xlint-formatter"))
    implementation("com.google.code.gson:gson:2.10.1")
    runtimeOnly(project(":xlint-nullability-tools"))
    runtimeOnly(project(":xlint-processor"))
    runtimeOnly(project(":xlint-jar-infer-service"))
    testImplementation("org.junit.jupiter:junit-jupiter-engine:5.10.2")
}

tasks.withType(com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar::class.java) {
    manifest {
        attributes["Main-Class"] = "com.github.tnoalex.runner.XLintRunner"
    }
    isZip64 = true
}
