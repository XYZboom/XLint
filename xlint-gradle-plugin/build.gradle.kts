plugins {
    kotlin("jvm") version "2.4.20"
    `java-gradle-plugin`
}

group = "com.github.tnoalex"
version = "1.0-SNAPSHOT"

repositories {
    mavenLocal()
    mavenCentral()
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("com.google.code.gson:gson:2.10.1")
    testImplementation(gradleTestKit())
    testImplementation("org.junit.jupiter:junit-jupiter-engine:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
    testImplementation("org.junit.jupiter:junit-jupiter-params:5.10.2")
    testImplementation("org.ow2.asm:asm:9.11.1")
}

tasks.test {
    dependsOn(":xlint-gradle-runner:shadowJar")
    doFirst {
        val archive = (project(":xlint-gradle-runner").tasks.getByName("shadowJar")
            as org.gradle.api.tasks.bundling.AbstractArchiveTask).archiveFile.get().asFile
        systemProperty("xlint.runner.shadowJar", archive.absolutePath)
    }
}

gradlePlugin {
    plugins {
        create("xlint") {
            id = "io.github.xyzboom.xlint"
            implementationClass = "io.github.xyzboom.xlint.gradle.XLintGradlePlugin"
        }
    }
}

tasks.named<Jar>("jar") {
    manifest {
        attributes["Implementation-Version"] = project.version
    }
}
