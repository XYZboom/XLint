package io.github.xyzboom.xlint.maven

import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.descriptor.PluginDescriptor
import org.apache.maven.project.MavenProject
import java.io.File

/** Packages annotated class directories into an annotated stub JAR. */
class XLintStubMojo : AbstractMojo() {
    @JvmField var project: MavenProject? = null
    @JvmField var plugin: PluginDescriptor? = null
    @JvmField var runnerJar: File? = null
    @JvmField var javaHome: File? = null
    @JvmField var maxHeap: String? = null
    @JvmField var skip: Boolean? = null
    @JvmField var outputFile: File? = null
    @JvmField var classesDirs: List<File>? = null

    override fun execute() {
        if (skip == true) {
            log.info("Skipping XLint stub (xlint.skip=true)")
            return
        }
        val mavenProject = project ?: throw MojoExecutionException("No Maven project injected")
        val basedir = mavenProject.basedir ?: throw MojoExecutionException("Maven project has no basedir")
        val output = outputFile?.let { resolveAgainst(basedir, it) }
            ?: File(mavenProject.build.directory, "nullaway-annotator/stub.jar")
        val dirs = if (!classesDirs.isNullOrEmpty()) {
            XLintMavenInputs.resolveExistingDirectories(basedir, classesDirs, "XLint annotated classes")
        } else {
            val default = mavenProject.build.outputDirectory
                ?.takeIf { it.isNotBlank() }
                ?.let { File(it).let { path -> if (path.isAbsolute) path else File(basedir, path.path) } }
                ?: throw MojoExecutionException("Maven project has no build outputDirectory")
            if (!default.isDirectory) {
                throw MojoExecutionException("XLint annotated classes directory not found: ${default.absolutePath}")
            }
            listOf(default)
        }
        val runner = XLintMavenRunner(plugin, runnerJar, javaHome, maxHeap)
        XLintStubSupport.generate(runner, output, dirs, basedir, log)
        log.info("Annotated stub JAR written to ${output.absolutePath}")
    }
}
