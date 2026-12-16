import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("com.google.devtools.ksp")
}

dependencies {
    api(project(":xlint-core"))
    implementation(project(":xlint-ksp-annotations"))
    ksp(project(":xlint-ksp"))
    implementation(project(":xlint-issues"))
    testImplementation("org.jetbrains.kotlin:kotlin-test")
}
val compileKotlin: KotlinCompile by tasks
compileKotlin.compilerOptions {
    freeCompilerArgs.set(listOf("-Xcontext-parameters"))
}