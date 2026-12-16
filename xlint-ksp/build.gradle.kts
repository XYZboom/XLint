plugins {
    id("com.google.devtools.ksp") version "2.3.15" apply false
}

dependencies {
    implementation(project(":xlint-core"))
    implementation(project(":xlint-ksp-annotations"))
    implementation("com.google.devtools.ksp:symbol-processing-api:2.3.6")
    implementation("com.squareup:kotlinpoet:2.3.0")
    implementation("com.squareup:kotlinpoet-ksp:2.3.0")
}