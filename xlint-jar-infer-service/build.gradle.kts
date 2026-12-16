dependencies {
    implementation(project(":xlint-core"))
    implementation("org.eclipse.lsp4j:org.eclipse.lsp4j:0.23.1")
    implementation("org.ow2.asm:asm:9.11.1")
    implementation("com.uber.nullaway:jar-infer-lib:0.14.4") {
        exclude(group = "NullAway.library-model", module = "library-model-generator")
    }
}
