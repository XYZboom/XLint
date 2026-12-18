dependencies {
    implementation(project(":xlint-nullability-model"))
    implementation("org.ow2.asm:asm:9.11.1")
    implementation("com.uber.nullaway:nullaway:0.14.4")
    // NullAway 0.14.4's DefaultLibraryModels initialization touches Error Prone's
    // javac Suppliers; keep this pinned with the NullAway/Error Prone test baseline.
    runtimeOnly("com.google.errorprone:error_prone_check_api:2.27.0")
    testImplementation("org.junit.jupiter:junit-jupiter-engine:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
}

tasks.test {
    jvmArgs("--add-exports", "jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED")
}
