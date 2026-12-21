package io.github.xyzboom.xlint.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile
import javax.inject.Inject

/**
 * Recursively discovers open-source/git/Maven dependency sources, runs the
 * NullAwayAnnotator source pipeline for those that provide a sources JAR, and
 * caches the resulting annotated stub JARs. Dependencies without a sources artifact
 * are logged and left to the existing bytecode JarInfer fallback.
 */
@CacheableTask
abstract class NullAwayDependencySourcesTask : DefaultTask() {
    @get:Classpath
    abstract val toolClasspath: ConfigurableFileCollection

    @get:Classpath
    abstract val annotatorClasspath: ConfigurableFileCollection

    @get:InputFiles
    @get:Classpath
    abstract val compileClasspath: ConfigurableFileCollection

    /**
     * One entry per dependency with a resolvable sources JAR:
     * `<group>:<artifact>:<version>\t<absolute-path-to-sources.jar>`.
     */
    @get:Input
    abstract val sourceEntries: ListProperty<String>

    /** Coordinates without a resolvable sources JAR (bytecode fallback). */
    @get:Input
    abstract val binaryEntries: ListProperty<String>

    /**
     * Coordinate -> path-separator-joined JARs in that dependency's own
     * transitive dependency closure. Each dependency is compiled against only
     * its closure, never the union of every project's classpath.
     */
    @get:Input
    abstract val dependencyClasspaths: MapProperty<String, String>

    @get:Input
    abstract val nullAwayVersion: Property<String>

    @get:Input
    abstract val errorProneVersion: Property<String>

    @get:Input
    abstract val errorPronePluginVersion: Property<String>

    @get:Input
    abstract val jsr305Version: Property<String>

    @get:Input
    abstract val harnessJvmArgs: Property<String>

    @get:Input
    abstract val annotatorVersion: Property<String>

    @get:Input
    abstract val nullableAnnotation: Property<String>

    @get:Input
    abstract val initializer: Property<String>

    @get:Input
    abstract val suppressRemainingErrors: Property<Boolean>

    @get:Input
    abstract val suppressRemainingAnnotation: Property<String>

    @get:Input
    abstract val languageLevel: Property<String>

    @get:Input
    abstract val gradleExecutable: Property<String>

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @get:Input
    abstract val useCache: Property<Boolean>

    @get:Internal
    abstract val workDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun analyze() {
        val outputRoot = outputDir.get().asFile
        outputRoot.deleteRecursively()
        outputRoot.mkdirs()
        val binaries = binaryEntries.get().map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        if (binaries.isNotEmpty()) {
            logger.lifecycle(
                "NullAway dependency source analysis: ${binaries.size} dependency(ies) have no source JAR; " +
                    "using bytecode JAR/JarInfer fallback for: ${binaries.joinToString(", ")}"
            )
        }
        val entries = sourceEntries.get()
            .map { parseEntry(it) }
            .sortedBy { it.first }
        if (entries.isEmpty()) {
            logger.lifecycle("NullAway dependency source analysis: no open-source dependency sources JARs found")
            return
        }
        val cache = NullAwaySourceCache(cacheDir.get().asFile.toPath())
        val converterFingerprint = if (useCache.get()) {
            NullAwayStubConverterFingerprint.compute(toolClasspath.files)
        } else {
            "cache-disabled"
        }
        val jarFile = NullAwayAnnotatorRunner.resolveAnnotatorJar(annotatorClasspath.files)
        val classpaths = if (dependencyClasspaths.isPresent) dependencyClasspaths.get() else emptyMap()
        for ((coordinate, sourceJar) in entries) {
            val compileFiles = classpaths[coordinate]
                .orEmpty()
                .split(File.pathSeparator)
                .map(::File)
                .filter { it.isFile && it.extension == "jar" }
                .sortedBy { it.absolutePath }
            val identity = mavenIdentity(coordinate, sourceJar)
            val fingerprint = fingerprint(coordinate, compileFiles, converterFingerprint)
            val target = File(outputRoot, safeName(coordinate) + ".jar")
            if (useCache.get()) {
                val cached = cache.lookup(identity, fingerprint)
                if (cached != null) {
                    Files.copy(cached, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    logger.lifecycle(
                        "NullAway dependency source stub cache hit for $coordinate; skipping source compile/analysis"
                    )
                    continue
                }
            }
            logger.lifecycle("NullAway dependency source analysis: analyzing $coordinate ($sourceJar)")
            try {
                analyzeOne(
                    coordinate = coordinate,
                    sourceJar = sourceJar,
                    target = target,
                    annotatorJar = jarFile,
                    compileFiles = compileFiles,
                    fingerprint = fingerprint,
                    cache = cache,
                    identity = identity,
                )
            } catch (e: Exception) {
                // A missing/broken source JAR must not break the whole check;
                // the binary JAR remains available to JarInfer.
                logger.warn(
                    "NullAway dependency source analysis failed for $coordinate; " +
                        "falling back to bytecode JAR/JarInfer: ${e.message}"
                )
            }
        }
    }

    private fun analyzeOne(
        coordinate: String,
        sourceJar: File,
        target: File,
        annotatorJar: File,
        compileFiles: List<File>,
        fingerprint: String,
        cache: NullAwaySourceCache,
        identity: NullAwaySourceCacheIdentity,
    ) {
        val workRoot = File(workDir.get().asFile, safeName(coordinate))
        val staging = File(workRoot, "staging")
        val annotatorWork = File(workRoot, "annotator")
        workRoot.deleteRecursively()
        staging.deleteRecursively()
        Files.createDirectories(File(staging, HARNESS_SOURCE_DIR).toPath())

        val packages = LinkedHashSet<String>()
        if (containsKotlinSources(sourceJar)) {
            throw GradleException(
                "source JAR contains Kotlin sources; Java-only NullAwayAnnotator cannot analyze " +
                    "Kotlin or mixed Kotlin/Java dependencies"
            )
        }
        unpackJavaSources(sourceJar, File(staging, HARNESS_SOURCE_DIR), packages)
        if (packages.isEmpty() && File(staging, HARNESS_SOURCE_DIR).walkTopDown().none { it.isFile && it.name.endsWith(".java") }) {
            throw GradleException("source JAR contains no Java source files")
        }
        val annotatedPackages = packages.sorted().joinToString(",").ifEmpty { "*" }
        writeHarness(staging, compileFiles, annotatedPackages, coordinate)

        val stubFile = File(workRoot, "stub.jar")
        stubFile.delete()
        NullAwayAnnotatorRunner.run(
            execOperations = execOperations,
            annotatorJar = annotatorJar,
            buildCommand = "\"${gradleExecutable.get()}\" compileJava --console=plain",
            rootProjectDir = staging,
            workRoot = annotatorWork,
            projectPathFromRoot = "",
            nullableAnnotation = nullableAnnotation.get(),
            initializer = initializer.get(),
            suppressRemainingAnnotation = suppressRemainingAnnotation.get()
                .takeIf { suppressRemainingErrors.get() },
            languageLevel = languageLevel.get(),
            annotatorOutputPath = HARNESS_ANNOTATOR_DIR,
        )
        val classesDir = File(annotatorWork, HARNESS_CLASSES_DIR)
        val classRecords = File(annotatorWork, HARNESS_ANNOTATOR_DIR)
            .walkTopDown()
            .filter { it.isFile && it.name == NullAwayAnnotateTask.CLASS_RECORDS_FILE }
            .maxByOrNull { it.lastModified() }
            ?: throw GradleException("AnnotatorScanner did not write class_records.tsv")
        val args = mutableListOf(
            stubFile.absolutePath,
            classesDir.absolutePath,
        )
        execOperations.javaexec { spec ->
            spec.setClasspath(toolClasspath)
            spec.mainClass.set(NullAwayGradleSupport.STUB_CONVERTER_MAIN_CLASS)
            spec.args(args)
        }
        if (!stubFile.isFile) {
            throw GradleException("NullAwayAnnotator stub converter produced no output")
        }
        val artifact = stubFile.readBytes()
        if (useCache.get()) {
            val stored = cache.store(identity, fingerprint, artifact)
            Files.copy(stored, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            logger.lifecycle(
                "Stored NullAway dependency source stub cache for $coordinate: ${cache.entryDir(identity, fingerprint)}"
            )
        } else {
            Files.copy(stubFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun writeHarness(
        staging: File,
        compileFiles: List<File>,
        annotatedPackages: String,
        coordinate: String,
    ) {
        val artifactName = coordinate.split(':').getOrNull(1)
        val version = coordinate.split(':').getOrNull(2)
        val classpathJars = compileFiles.filterNot { file ->
            artifactName != null && version != null &&
                file.name == "$artifactName-$version.jar"
        }
        val classpathLines = classpathJars.joinToString("\n") { "        implementation files(${groovyString(it.absolutePath)})" }
        File(staging, "settings.gradle").writeText(
            "rootProject.name = 'xlint-nullaway-source-harness'\n"
        )
        val jvmArgs = harnessJvmArgs.get().trim()
        if (jvmArgs.isNotEmpty()) {
            File(staging, "gradle.properties").writeText(
                "org.gradle.jvmargs=${jvmArgs}\n"
            )
        }
        File(staging, "build.gradle").writeText(
            """
            plugins {
                id 'java'
                id 'net.ltgt.errorprone' version '${errorPronePluginVersion.get()}'
            }

            repositories {
                mavenCentral()
            }

            dependencies {
            $classpathLines
                implementation 'com.google.code.findbugs:jsr305:${jsr305Version.get()}'
                annotationProcessor 'edu.ucr.cs.riple.annotator:annotator-scanner:${annotatorVersion.get()}'
                annotationProcessor 'com.uber.nullaway:nullaway:${nullAwayVersion.get()}'
                errorprone 'com.google.errorprone:error_prone_core:${errorProneVersion.get()}'
            }

            sourceSets {
                main {
                    java {
                        srcDirs = ['${HARNESS_SOURCE_DIR}']
                        exclude '**/module-info.java'
                    }
                }
            }

            def annotatorOut = layout.projectDirectory.dir('${HARNESS_ANNOTATOR_DIR}')
            def nullawayConfig = annotatorOut.file("nullaway.xml").asFile
            def scannerConfig = annotatorOut.file("scanner.xml").asFile

            tasks.withType(JavaCompile).configureEach {
                destinationDirectory.set(layout.projectDirectory.dir('${HARNESS_CLASSES_DIR}'))
                options.errorprone {
                    disableAllChecks = true
                    check('NullAway', net.ltgt.gradle.errorprone.CheckSeverity.WARN)
                    check('AnnotatorScanner', net.ltgt.gradle.errorprone.CheckSeverity.ERROR)
                    option('NullAway:AnnotatedPackages', ${groovyString(annotatedPackages)})
                    option('NullAway:SerializeFixMetadata', 'true')
                    option('NullAway:FixSerializationConfigPath', nullawayConfig.absolutePath)
                    option('AnnotatorScanner:ConfigPath', scannerConfig.absolutePath)
                }
                options.compilerArgs += ['-Xmaxerrs', '100000', '-Xmaxwarns', '100000']
            }
            """.trimIndent() + "\n"
        )
    }

    private fun containsKotlinSources(sourceJar: File): Boolean = ZipFile(sourceJar).use { zip ->
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!entry.isDirectory && (entry.name.endsWith(".kt") || entry.name.endsWith(".kts"))) {
                return@use true
            }
        }
        false
    }

    private fun unpackJavaSources(sourceJar: File, sourceRoot: File, packages: MutableSet<String>) {
        val root = sourceRoot.toPath().toAbsolutePath().normalize()
        ZipFile(sourceJar).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory || !entry.name.endsWith(".java")) continue
                if (entry.name.endsWith("/module-info.java") || entry.name == "module-info.java") continue
                if (entry.name.startsWith("META-INF/")) continue
                val relative = entry.name.removePrefix("java/")
                val destination = root.resolve(relative).normalize()
                require(destination.startsWith(root)) {
                    "Source JAR entry escapes source directory: ${entry.name}"
                }
                Files.createDirectories(destination.parent ?: root)
                zip.getInputStream(entry).use { input ->
                    Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING)
                }
                val text = Files.readString(destination)
                Regex("""^\s*package\s+([\w.]+)\s*;""", RegexOption.MULTILINE).find(text)?.let {
                    packages.add(it.groupValues[1])
                }
            }
        }
    }

    private fun mavenIdentity(coordinate: String, sourceJar: File): NullAwaySourceCacheIdentity {
        val parts = coordinate.split(':')
        require(parts.size >= 3) { "Invalid Maven coordinate: $coordinate" }
        val sha = sha256Hex(sourceJar)
        val key = "maven:${parts[0]}:${parts[1]}:${parts[2]}:sources:$sha"
        return NullAwaySourceCacheIdentity(
            cacheKey = key,
            sourceKind = "maven-source-jar",
            source = coordinate,
        )
    }

    private fun fingerprint(
        coordinate: String,
        compileFiles: List<File>,
        converterFingerprint: String,
    ): String {
        val config = listOf(
            coordinate,
            nullAwayVersion.get(),
            errorProneVersion.get(),
            annotatorVersion.get(),
            nullableAnnotation.get(),
            initializer.get(),
            suppressRemainingErrors.get().toString(),
            suppressRemainingAnnotation.get(),
            languageLevel.get(),
            gradleExecutable.get(),
            errorPronePluginVersion.get(),
            jsr305Version.get(),
            harnessJvmArgs.get(),
            compileFiles.joinToString("\u0000") {
                "${it.name}:${NullAwaySourceCache.sha256Hex(it)}"
            },
            converterFingerprint,
        ).joinToString("\u0000")
        return NullAwaySourceCacheFingerprint(
            cacheFormatVersion = "stub-1",
            nullAwayVersion = nullAwayVersion.get(),
            annotatorVersion = annotatorVersion.get(),
            errorProneVersion = errorProneVersion.get(),
            jdkVersion = System.getProperty("java.version") ?: "unknown",
            configFingerprint = NullAwaySourceCache.sha256Hex(config),
        ).canonicalString()
    }

    private fun parseEntry(raw: String): Pair<String, File> {
        val tab = raw.indexOf('\t')
        require(tab > 0) { "Invalid dependency source entry: $raw" }
        val coordinate = raw.substring(0, tab).trim()
        val file = File(raw.substring(tab + 1).trim())
        require(file.isFile) { "Dependency source JAR does not exist: $file" }
        return coordinate to file
    }

    private fun safeName(coordinate: String): String =
        coordinate.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun sha256Hex(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun groovyString(value: String): String =
        "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"

    private companion object {
        const val HARNESS_SOURCE_DIR = "sources"
        const val HARNESS_CLASSES_DIR = "classes"
        const val HARNESS_ANNOTATOR_DIR = "annotator-out"
    }
}


