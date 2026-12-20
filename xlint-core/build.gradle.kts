import java.time.ZonedDateTime

dependencies {
    implementation("org.ow2.asm:asm:9.11.1")
    api(project(":xlint-nullability-model"))
    api("org.jgrapht:jgrapht-core:1.5.2")
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.4.20")
    implementation("org.slf4j:slf4j-api:2.0.12")
    implementation("com.google.code.gson:gson:2.10.1")
    testImplementation("org.junit.jupiter:junit-jupiter-engine:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
    implementation("org.yaml:snakeyaml:2.2")
    api("ch.qos.logback:logback-classic:1.4.14")
    implementation("org.mvel:mvel2:2.5.0.Final")
    implementation("org.reflections:reflections:0.10.2")
    implementation("org.eclipse.lsp4j:org.eclipse.lsp4j:0.23.1")
    api("org.jetbrains.kotlin:kotlin-analysis-api:2.5.0")
}

val xlintMetaVersion = version.toString()
val xlintMetaResourceDir = sourceSets.main.get().resources.srcDirs.first()

tasks.register("writeProperties") {
    doLast {
        val properties = mapOf(
            "meta.XLintVersion" to xlintMetaVersion,
            "meta.XLintBuildTime" to ZonedDateTime.now()
        )

        val content = properties.entries.joinToString("\n") { (key, value) ->
            "$key=$value"
        }

        val propertyFile = File(xlintMetaResourceDir, "xlint-meta.properties")
        if (!propertyFile.exists()) {
            propertyFile.createNewFile()
        }

        propertyFile.writeText(content)
    }
}

tasks.getByName("compileJava") {
    dependsOn("writeProperties")
}
