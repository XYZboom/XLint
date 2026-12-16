dependencies {
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("org.ow2.asm:asm:9.11.1")
    implementation("com.uber.nullaway:jar-infer-lib:0.14.4") {
        exclude(group = "NullAway.library-model", module = "library-model-generator")
    }
}
