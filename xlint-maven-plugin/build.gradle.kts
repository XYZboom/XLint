plugins {
    `maven-publish`
}

group = "io.github.xyzboom"

dependencies {
    compileOnly("org.apache.maven:maven-plugin-api:3.8.6")
    compileOnly("org.apache.maven:maven-core:3.8.6")
    implementation(project(":xlint-runner-api"))
    runtimeOnly(project(":xlint-runner")) {
        isTransitive = false
    }
    testImplementation("org.junit.jupiter:junit-jupiter-engine:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
    testImplementation("org.apache.maven:maven-plugin-api:3.8.6")
    testImplementation("org.apache.maven:maven-core:3.8.6")
}

tasks.processResources {
    inputs.property("version", project.version)
    filesMatching("META-INF/maven/plugin.xml") {
        filter { line -> line.replace("@VERSION@", project.version.toString()) }
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            pom {
                name.set("XLint Maven Plugin")
                description.set("Runs XLint compiler analysis from Maven using the shared XLint runner.")
                withXml {
                    val root = asNode()
                    val packaging = root.get("packaging")
                    if (packaging is groovy.util.NodeList && packaging.isNotEmpty()) {
                        (packaging[0] as groovy.util.Node).setValue("maven-plugin")
                    } else {
                        root.appendNode("packaging", "maven-plugin")
                    }
                }
            }
        }
    }
}
