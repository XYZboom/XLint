package io.github.xyzboom.xlint.gradle

import org.gradle.api.Project
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.jvm.JvmLibrary
import org.gradle.language.base.artifact.SourcesArtifact
import java.io.File

internal data class CollectedDependencySources(
    val sourceEntries: List<String>,
    val binaryEntries: List<String>,
    val compileClasspath: Set<File>,
)

/**
 * Collects the resolved dependency graph (including transitive dependencies)
 * from all analyzable projects. A dependency is considered open-source when a
 * `sources` JAR can be resolved from the configured repositories.
 */
internal object NullAwayDependencyCollector {
    fun collect(project: Project): CollectedDependencySources {
        val components = LinkedHashMap<String, ComponentIdentifier>()
        val classpath = LinkedHashSet<File>()
        val configurations = project.allprojects.flatMap { candidate ->
            candidate.configurations.filter { configuration ->
                configuration.name == "compileClasspath" || configuration.name == "runtimeClasspath"
            }
        }
        for (configuration in configurations) {
            try {
                classpath += configuration.resolve()
            } catch (_: Exception) {
                // A non-resolvable configuration must not break analysis of
                // other projects in the build.
            }
            try {
                configuration.incoming.resolutionResult.allComponents.forEach { component ->
                    val id = component.id as? ModuleComponentIdentifier ?: return@forEach
                    components.putIfAbsent("${id.group}:${id.module}:${id.version}", component.id)
                }
            } catch (_: Exception) {
                // Ignore unresolved configuration graphs; unresolved binary
                // jars still go through the normal classpath fallback.
            }
        }
        val sourceEntries = ArrayList<String>()
        val binaryEntries = ArrayList<String>()
        for ((coordinate, componentId) in components.entries.sortedBy { it.key }) {
            val sourceJar = resolveSourceJar(project, componentId)
            if (sourceJar != null) {
                sourceEntries += "$coordinate\t${sourceJar.absolutePath}"
            } else {
                binaryEntries += coordinate
            }
        }
        return CollectedDependencySources(sourceEntries, binaryEntries, classpath)
    }

    private fun resolveSourceJar(project: Project, componentId: ComponentIdentifier): File? = try {
        val result = project.dependencies.createArtifactResolutionQuery()
            .forComponents(componentId)
            .withArtifacts(JvmLibrary::class.java, SourcesArtifact::class.java)
            .execute()
        result.resolvedComponents
            .firstOrNull { it.id == componentId }
            ?.getArtifacts(SourcesArtifact::class.java)
            ?.filterIsInstance<org.gradle.api.artifacts.result.ResolvedArtifactResult>()
            ?.mapNotNull { artifact -> artifact.file.takeIf { it.isFile } }
            ?.sortedBy { it.absolutePath }
            ?.firstOrNull()
    } catch (_: Exception) {
        null
    }

    fun gradleExecutable(project: Project): String {
        val home = project.gradle.gradleHomeDir
        if (home != null) {
            val candidate = if (System.getProperty("os.name").lowercase().contains("windows")) {
                File(home, "bin/gradle.bat")
            } else {
                File(home, "bin/gradle")
            }
            if (candidate.isFile) return candidate.absolutePath
        }
        return "gradle"
    }
}
