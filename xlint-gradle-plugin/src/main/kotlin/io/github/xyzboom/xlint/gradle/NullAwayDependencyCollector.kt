package io.github.xyzboom.xlint.gradle

import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.jvm.JvmLibrary
import org.gradle.language.base.artifact.SourcesArtifact
import java.io.File

internal data class CollectedDependencySources(
    val sourceEntries: List<String>,
    val binaryEntries: List<String>,
    val compileClasspath: Set<File>,
    /** Coordinate -> the dependency's own transitive dependency jars (never the whole build classpath). */
    val dependencyClasspaths: Map<String, List<File>>,
)

/**
 * Collects the resolved dependency graph (including transitive dependencies)
 * from all analyzable projects. A dependency is considered open-source when a
 * `sources` JAR can be resolved from the configured repositories.
 *
 * Only external module dependencies are dependency sources; project modules are
 * traversed to discover their external dependencies but are not analyzed here.
 * `compileOnly`-only artifacts are excluded: they are build-time tooling, not
 * project dependencies whose nullability facts should be inferred.
 */
internal object NullAwayDependencyCollector {
    fun collect(
        project: Project,
        directOnly: Boolean = false,
        includeCoordinates: Set<String> = emptySet(),
    ): CollectedDependencySources {
        val components = LinkedHashMap<String, ComponentIdentifier>()
        val dependencyClasspaths = LinkedHashMap<String, MutableSet<File>>()

        for (candidate in listOf(project)) {
            val compileOnlyKeys = compileOnlyKeys(candidate)
            val configurations = candidate.configurations.filter { configuration ->
                val name = configuration.name
                val isClasspath = name == "compileClasspath" || name == "runtimeClasspath" ||
                    name.endsWith("CompileClasspath") || name.endsWith("RuntimeClasspath")
                isClasspath && !name.contains("test", ignoreCase = true)
            }
            for (configuration in configurations) {
                val graph = resolveGraph(configuration) ?: continue
                val excludedKeys = if (configuration.name == "compileClasspath" ||
                    configuration.name.endsWith("CompileClasspath")
                ) compileOnlyKeys else emptySet()
                val modules = if (directOnly) {
                    val selected = LinkedHashSet<ComponentIdentifier>()
                    selected.addAll(graph.directModules(excludedKeys))
                    if (includeCoordinates.isNotEmpty()) {
                        selected.addAll(
                            graph.reachableModules(excludedKeys).filter { dependency ->
                                val module = dependency as? ModuleComponentIdentifier ?: return@filter false
                                "${module.group}:${module.module}" in includeCoordinates
                            }
                        )
                    }
                    selected
                } else {
                    graph.reachableModules(excludedKeys)
                }
                for (componentId in modules) {
                    val moduleId = componentId as? ModuleComponentIdentifier ?: continue
                    val coordinate = "${moduleId.group}:${moduleId.module}:${moduleId.version}"
                    components.putIfAbsent(coordinate, componentId)
                    val files = graph.transitiveFiles(componentId, excludedKeys)
                    dependencyClasspaths.getOrPut(coordinate) { linkedSetOf() }.addAll(files)
                }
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
        val platformClasspath = AndroidSourceSetSupport.resolveAndroidJar(project)
            ?.let { listOf(it) }
            .orEmpty()
        val classpaths = dependencyClasspaths.mapValues { (_, files) ->
            (files + platformClasspath)
                .filter { it.isFile }
                .distinctBy { it.absolutePath }
                .sortedBy { it.absolutePath }
                .toList()
        }
        return CollectedDependencySources(
            sourceEntries = sourceEntries,
            binaryEntries = binaryEntries,
            compileClasspath = classpaths.values.flatten().toSet(),
            dependencyClasspaths = classpaths,
        )
    }

    private data class ResolvedGraph(
        val rootId: ComponentIdentifier,
        val directDependencies: Map<ComponentIdentifier, Set<ComponentIdentifier>>,
        val artifactFiles: Map<ComponentIdentifier, Set<File>>,
    ) {
        fun directModules(excludedKeys: Set<String>): Set<ComponentIdentifier> {
            val result = LinkedHashSet<ComponentIdentifier>()
            for (dependency in directDependencies[rootId].orEmpty()) {
                if (isExcluded(dependency, excludedKeys)) continue
                if (dependency is ModuleComponentIdentifier) result.add(dependency)
            }
            return result
        }

        fun reachableModules(excludedKeys: Set<String>): Set<ComponentIdentifier> {
            val result = LinkedHashSet<ComponentIdentifier>()
            val visited = LinkedHashSet<ComponentIdentifier>()
            val stack = ArrayDeque<ComponentIdentifier>()
            stack.add(rootId)
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                if (!visited.add(current)) continue
                if (isExcluded(current, excludedKeys)) continue
                if (current is ModuleComponentIdentifier) result.add(current)
                for (dependency in directDependencies[current].orEmpty()) {
                    if (isExcluded(dependency, excludedKeys)) continue
                    stack.add(dependency)
                }
            }
            return result
        }

        fun transitiveFiles(componentId: ComponentIdentifier, excludedKeys: Set<String>): Set<File> {
            val result = LinkedHashSet<File>()
            val visited = LinkedHashSet<ComponentIdentifier>()
            val stack = ArrayDeque<ComponentIdentifier>()
            for (dependency in directDependencies[componentId].orEmpty()) {
                stack.add(dependency)
            }
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                if (!visited.add(current)) continue
                if (isExcluded(current, excludedKeys)) continue
                result.addAll(artifactFiles[current].orEmpty())
                for (dependency in directDependencies[current].orEmpty()) {
                    if (!isExcluded(dependency, excludedKeys)) stack.add(dependency)
                }
            }
            return result
        }

        private fun isExcluded(id: ComponentIdentifier, excludedKeys: Set<String>): Boolean {
            if (excludedKeys.isEmpty()) return false
            val module = id as? ModuleComponentIdentifier ?: return false
            return "${module.group}:${module.module}" in excludedKeys
        }
    }

    private fun resolveGraph(configuration: Configuration): ResolvedGraph? = try {
        val root = configuration.incoming.resolutionResult.root
        val directDependencies = LinkedHashMap<ComponentIdentifier, MutableSet<ComponentIdentifier>>()
        val visited = LinkedHashSet<ComponentIdentifier>()
        val stack = ArrayDeque<ResolvedComponentResult>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (!visited.add(current.id)) continue
            val dependencies = directDependencies.getOrPut(current.id) { linkedSetOf() }
            for (dependency in current.dependencies) {
                val resolved = dependency as? ResolvedDependencyResult ?: continue
                // A BOM/platform constraint is not a dependency: following it
                // would make every BOM member look like a dependency of every
                // member (e.g. jackson-core -> jackson-databind).
                if (resolved.isConstraint) continue
                val selected = resolved.selected
                dependencies.add(selected.id)
                stack.add(selected)
            }
        }
        val artifactFiles = LinkedHashMap<ComponentIdentifier, MutableSet<File>>()
        val artifacts = configuration.incoming.artifactView { view ->
            view.lenient(true)
        }.artifacts
        for (artifact in artifacts.artifacts) {
            val file = artifact.file
            if (file.isFile) {
                artifactFiles.getOrPut(artifact.id.componentIdentifier) { linkedSetOf() }.add(file)
            }
        }
        ResolvedGraph(
            rootId = root.id,
            directDependencies = directDependencies.mapValues { (_, values) -> values.toSet() },
            artifactFiles = artifactFiles.mapValues { (_, values) -> values.toSet() },
        )
    } catch (_: Exception) {
        null
    }

    private fun compileOnlyKeys(project: Project): Set<String> {
        val configurations = project.configurations.filter { configuration ->
            configuration.name == "compileOnly" || configuration.name.endsWith("CompileOnly")
        }
        return configurations.flatMap { configuration ->
            configuration.allDependencies.filterIsInstance<org.gradle.api.artifacts.ModuleDependency>()
                .mapNotNull { dependency ->
                    val group = dependency.group ?: return@mapNotNull null
                    val name = dependency.name
                    "$group:$name"
                }
        }.toSet()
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
