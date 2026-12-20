package io.github.xyzboom.xlint.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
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
 * caches the resulting XAP snapshots. Dependencies without a sources artifact
 * are logged and left to the existing bytecode JarInfer fallback.
 */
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
    abstract val annotatorVersion: Property<String>

    @get:Input
    abstract val nullableAnnotation: Property<String>

    @get:Input
    abstract val initializer: Property<String>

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
            NullAwaySnapshotConverterFingerprint.compute(toolClasspath.files)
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
            val legacyFingerprint = legacyFingerprint(coordinate, sourceJar, compileFiles, converterFingerprint)
            val target = File(outputRoot, safeName(coordinate) + ".json")
            if (useCache.get()) {
                val cached = cache.lookup(identity, fingerprint)
                    ?: cache.migrateLegacy(identity, fingerprint, legacyFingerprint)?.also {
                        logger.lifecycle(
                            "Migrated legacy NullAway dependency source cache for $coordinate"
                        )
                    }
                if (cached != null) {
                    Files.copy(cached, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    logger.lifecycle(
                        "NullAway dependency source cache hit for $coordinate; skipping source compile/analysis"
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
        Files.createDirectories(File(staging, "src/main/java").toPath())

        val packages = LinkedHashSet<String>()
        if (containsKotlinSources(sourceJar)) {
            throw GradleException(
                "source JAR contains Kotlin sources; Java-only NullAwayAnnotator cannot analyze " +
                    "Kotlin or mixed Kotlin/Java dependencies"
            )
        }
        unpackJavaSources(sourceJar, File(staging, "src/main/java"), packages)
        if (packages.isEmpty() && File(staging, "src/main/java").walkTopDown().none { it.isFile && it.name.endsWith(".java") }) {
            throw GradleException("source JAR contains no Java source files")
        }
        generateAndroidRStubs(sourceJar, coordinate, File(staging, "src/main/java"))
        val annotatedPackages = packages.sorted().joinToString(",").ifEmpty { "*" }
        writeHarness(staging, compileFiles, annotatedPackages, coordinate)

        val snapshotFile = File(workRoot, "snapshot.json")
        snapshotFile.delete()
        NullAwayAnnotatorRunner.run(
            execOperations = execOperations,
            annotatorJar = annotatorJar,
            buildCommand = "\"${gradleExecutable.get()}\" compileJava --console=plain",
            rootProjectDir = staging,
            workRoot = annotatorWork,
            projectPathFromRoot = "",
            nullableAnnotation = nullableAnnotation.get(),
            initializer = initializer.get(),
            suppressRemainingAnnotation = suppressRemainingAnnotation.get(),
            languageLevel = languageLevel.get(),
        )
        val classesDir = File(annotatorWork, "build/classes/java/main")
        val classRecords = File(annotatorWork, NullAwayAnnotateTask.ANNOTATOR_OUTPUT_DIR)
            .walkTopDown()
            .filter { it.isFile && it.name == NullAwayAnnotateTask.CLASS_RECORDS_FILE }
            .maxByOrNull { it.lastModified() }
            ?: throw GradleException("AnnotatorScanner did not write class_records.tsv")
        val args = mutableListOf(
            snapshotFile.absolutePath,
            "--analyzed-classes",
            classRecords.absolutePath,
            classesDir.absolutePath,
        )
        execOperations.javaexec { spec ->
            spec.setClasspath(toolClasspath)
            spec.mainClass.set(NullAwayGradleSupport.SNAPSHOT_CONVERTER_MAIN_CLASS)
            spec.args(args)
        }
        if (!snapshotFile.isFile) {
            throw GradleException("NullAwayAnnotator snapshot converter produced no output")
        }
        val snapshotJson = snapshotFile.readText()
        if (useCache.get()) {
            val stored = cache.store(identity, fingerprint, snapshotJson)
            Files.copy(stored, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            logger.lifecycle(
                "Stored NullAway dependency source cache for $coordinate: ${cache.entryDir(identity, fingerprint)}"
            )
        } else {
            Files.copy(snapshotFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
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
        File(staging, "gradle.properties").writeText(
            "org.gradle.jvmargs=-Xmx12g -XX:MaxMetaspaceSize=1536m\n"
        )
        File(staging, "build.gradle").writeText(
            """
            plugins {
                id 'java'
                id 'net.ltgt.errorprone' version '${ERROR_PRONE_PLUGIN_VERSION}'
            }

            repositories {
                mavenCentral()
            }

            dependencies {
            $classpathLines
                implementation 'com.google.code.findbugs:jsr305:${JSR305_VERSION}'
                annotationProcessor 'edu.ucr.cs.riple.annotator:annotator-scanner:${annotatorVersion.get()}'
                annotationProcessor 'com.uber.nullaway:nullaway:${nullAwayVersion.get()}'
                errorprone 'com.google.errorprone:error_prone_core:${errorProneVersion.get()}'
            }

            sourceSets {
                main {
                    java {
                        exclude '**/module-info.java'
                    }
                }
            }

            def annotatorOut = layout.buildDirectory.dir("nullaway-annotator/annotator")
            def nullawayConfig = annotatorOut.get().file("nullaway.xml").asFile
            def scannerConfig = annotatorOut.get().file("scanner.xml").asFile

            tasks.withType(JavaCompile).configureEach {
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

    private fun generateAndroidRStubs(sourceJar: File, coordinate: String, sourceRoot: File) {
        val parts = coordinate.split(':')
        val artifact = parts.getOrNull(1) ?: return
        val version = parts.getOrNull(2) ?: return
        val versionDir = sourceJar.absoluteFile.parentFile?.parentFile ?: return
        val aar = versionDir.walkTopDown().maxDepth(2)
            .firstOrNull { it.isFile && it.name == "$artifact-$version.aar" }
            ?: return
        val rTxt = ZipFile(aar).use { zip ->
            val entry = zip.getEntry("R.txt") ?: return@use null
            zip.getInputStream(entry).bufferedReader().use { it.readText() }
        } ?: return

        val packages = LinkedHashSet<String>()
        sourceRoot.walkTopDown().filter { it.isFile && it.name.endsWith(".java") }.forEach { file ->
            val text = file.readText()
            Regex("""import\s+([A-Za-z0-9_.]+)\.R\s*;""").findAll(text).forEach {
                packages.add(it.groupValues[1])
            }
        }
        if (packages.isEmpty()) return

        val types = linkedMapOf<String, MutableList<Pair<String, Boolean>>>()
        for (line in rTxt.lineSequence()) {
            val text = line.trim()
            val array = Regex("""^int\[\]\s+(\w+)\s+(\w+)\b""").find(text)
            if (array != null) {
                types.getOrPut(array.groupValues[1]) { mutableListOf() }
                    .add(array.groupValues[2] to true)
                continue
            }
            val scalar = Regex("""^int\s+(\w+)\s+(\w+)\b""").find(text)
            if (scalar != null) {
                types.getOrPut(scalar.groupValues[1]) { mutableListOf() }
                    .add(scalar.groupValues[2] to false)
            }
        }

        for (pkg in packages) {
            val packageDir = sourceRoot.resolve(pkg.replace('.', '/'))
            val rFile = packageDir.resolve("R.java")
            if (rFile.isFile) continue
            Files.createDirectories(packageDir.toPath())
            val body = buildString {
                appendLine("package $pkg;")
                appendLine("@SuppressWarnings(\"unused\")")
                appendLine("public final class R {")
                for ((type, fields) in types) {
                    appendLine("    public static final class $type {")
                    for ((name, isArray) in fields.distinctBy { it.first }) {
                        val value = if (isArray) "{}" else "0"
                        val fieldType = if (isArray) "int[]" else "int"
                        appendLine("        public static final $fieldType $name = $value;")
                    }
                    appendLine("    }")
                }
                appendLine("}")
            }
            Files.writeString(rFile.toPath(), body)
        }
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

    private fun legacyFingerprint(
        coordinate: String,
        sourceJar: File,
        compileFiles: List<File>,
        converterFingerprint: String,
    ): List<String> {
        val oldConfig = listOf(
            coordinate,
            sourceJar.absolutePath,
            nullAwayVersion.get(),
            errorProneVersion.get(),
            annotatorVersion.get(),
            nullableAnnotation.get(),
            initializer.get(),
            suppressRemainingAnnotation.get(),
            languageLevel.get(),
            gradleExecutable.get(),
            "4.4.0",
        ).joinToString("\u0000")
        val oldClasspath = compileFiles.joinToString("\u0000") { "${it.absolutePath}:${it.length()}" }
        val jdk = System.getProperty("java.version") ?: "unknown"
        val old7 = listOf(
            "0.1",
            nullAwayVersion.get(),
            annotatorVersion.get(),
            errorProneVersion.get(),
            jdk,
            NullAwaySourceCache.sha256Hex(oldConfig),
            NullAwaySourceCache.sha256Hex(oldClasspath),
        ).joinToString("\u0000")
        val intermediateConfig = listOf(
            coordinate,
            sourceJar.absolutePath,
            nullAwayVersion.get(),
            errorProneVersion.get(),
            annotatorVersion.get(),
            nullableAnnotation.get(),
            initializer.get(),
            suppressRemainingAnnotation.get(),
            languageLevel.get(),
            gradleExecutable.get(),
            "4.4.0",
            oldClasspath,
            converterFingerprint,
        ).joinToString("\u0000")
        val intermediate6 = listOf(
            "0.1",
            nullAwayVersion.get(),
            annotatorVersion.get(),
            errorProneVersion.get(),
            jdk,
            NullAwaySourceCache.sha256Hex(intermediateConfig),
        ).joinToString("\u0000")
        return listOf(old7, intermediate6).distinct()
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
            suppressRemainingAnnotation.get(),
            languageLevel.get(),
            gradleExecutable.get(),
            ERROR_PRONE_PLUGIN_VERSION,
            JSR305_VERSION,
            compileFiles.joinToString("\u0000") {
                "${it.name}:${NullAwaySourceCache.sha256Hex(it)}"
            },
            converterFingerprint,
        ).joinToString("\u0000")
        return NullAwaySourceCacheFingerprint(
            protocolVersion = "0.1",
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
        private const val ERROR_PRONE_PLUGIN_VERSION = "4.4.0"
        private const val JSR305_VERSION = "3.0.2"
    }
}
