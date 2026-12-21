package io.github.xyzboom.xlint.maven

import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.descriptor.PluginDescriptor
import org.apache.maven.project.MavenProject
import java.io.File

/** Generates NullAway's curated library models as an annotated stub JAR. */
class XLintLibraryModelsMojo : AbstractMojo() {
    @JvmField var project: MavenProject? = null
    @JvmField var plugin: PluginDescriptor? = null
    @JvmField var runnerJar: File? = null
    @JvmField var javaHome: File? = null
    @JvmField var maxHeap: String? = null
    @JvmField var skip: Boolean? = null
    @JvmField var outputFile: File? = null
    @JvmField var jspecifyJdkAstubx: File? = null
    @JvmField var lookupClasspath: List<File>? = null
    @JvmField var skipJSpecifyJdk: Boolean? = null
    @JvmField var skipDefaultLibraryModels: Boolean? = null
    @JvmField var skipCuratedModels: Boolean? = null

    override fun execute() {
        if (skip == true) {
            log.info("Skipping XLint library models generation (xlint.skip=true)")
            return
        }
        val mavenProject = project ?: throw MojoExecutionException("No Maven project injected")
        val basedir = mavenProject.basedir ?: throw MojoExecutionException("Maven project has no basedir")
        val output = outputFile?.let { resolveAgainst(basedir, it) }
            ?: XLintLibraryModelsSupport.defaultOutput(File(mavenProject.build.directory))
        val astubx = jspecifyJdkAstubx?.let { file ->
            val resolved = file.canonicalFile
            if (!resolved.isFile) {
                throw MojoExecutionException(
                    "XLint jspecify-jdk.astubx not found: ${resolved.absolutePath}"
                )
            }
            resolved
        }
        val runner = XLintMavenRunner(plugin, runnerJar, javaHome, maxHeap)
        XLintLibraryModelsSupport.generate(
            runner = runner,
            output = output,
            workDir = basedir,
            log = log,
            lookupClasspath = XLintMavenInputs.resolveExistingFiles(
                basedir,
                lookupClasspath,
                "XLint library-models lookup classpath",
            ),
            jspecifyJdkAstubx = astubx,
            skipJSpecifyJdk = skipJSpecifyJdk == true,
            skipDefaultLibraryModels = skipDefaultLibraryModels == true,
            skipCuratedModels = skipCuratedModels == true,
        )
        log.info("NullAway library models stub written to ${output.absolutePath}")
    }
}
