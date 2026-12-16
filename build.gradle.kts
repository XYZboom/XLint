plugins {
    kotlin("jvm") version "2.4.20"
    id("com.google.devtools.ksp") version "2.3.15" apply false
    id("io.github.xyzboom.xlint")
}

repositories {
    mavenLocal()
    mavenCentral()
}

allprojects {
    group = "com.github.tnoalex"
    version = "1.0-SNAPSHOT"
}

tasks.jar {
    enabled = false
}

xlint {
    report {
        console.set(true)
    }
}

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")

    kotlin {
        jvmToolchain(17)
    }

    tasks.test {
        useJUnitPlatform()
    }

    configurations.forEach {
        it.exclude(group = "org.slf4j", module = "slf4j-reload4j")
    }

    tasks.withType<Jar> {
        isZip64 = true
    }

    repositories {
        mavenLocal()
        maven("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies")
        maven {
            url = uri("https://maven.pkg.jetbrains.space/kotlin/p/kotlin/kotlin-ide-plugin-dependencies/")
        }
        maven {
            url = uri("https://www.jetbrains.com/intellij-repository/releases/")
        }
        maven {
            url = uri("https://maven.aliyun.com/repository/public/")
        }
        mavenCentral()
    }
}

