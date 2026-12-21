package com.github.tnoalex.runner

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.TreeMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Builds annotated stub copies for every classpath entry from already-annotated
 * stub JARs. No snapshot/fact protocol is involved: the annotation JARs are
 * the only transport between converters and KAA.
 *
 * Owners that are annotated but absent from every classpath entry (for example
 * JDK bootstrap classes) are emitted as one extra SDK stub jar. Annotated SDK
 * owners (java.*, javax.*, jdk.*, sun.*) are always emitted into that jar too,
 * even when a dependency entry such as Android's android.jar contains an
 * unannotated copy, so KAA's SDK module resolves the annotated stub first.
 */
object StubClasspathBuilder {
    const val BUILDER_VERSION = "stub-merge-1"

    fun defaultCacheDir(): Path {
        val configured = System.getenv("XLINT_OVERLAY_CACHE_DIR")?.trim().orEmpty()
        if (configured.isNotEmpty()) return Path.of(configured)
        val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() }
            ?: error("Unable to determine user.home for stub cache")
        return Path.of(home).resolve(".xlint").resolve("nullability-overlays")
    }

    data class Result(
        val classpath: List<Path>,
        val stubbedEntries: Int,
        val annotatedClasses: Int,
        val cacheHits: Int,
        val sdkStubJar: Path?,
        val stubOwners: Set<String> = emptySet(),
        val shadowWarnings: List<String> = emptyList(),
        val stubJarOrigins: Map<Path, StubOrigin> = emptyMap(),
        val stubOriginOverrides: List<String> = emptyList(),
    )

    private const val BUILDER_VERSION_KEY = "stub-merge-1"

    private val SDK_OWNER_PREFIXES = listOf("java/", "javax/", "jdk/", "sun/", "com/sun/")

    private class AnnotatedIndex(
        val classes: Map<String, ByteArray>,
        val sourceJars: List<Path>,
        val origins: Map<Path, StubOrigin>,
        val originOverrides: List<String>,
    )

    private data class ChosenClass(
        val bytes: ByteArray,
        val origin: StubOrigin,
        val jar: Path,
    )

    fun prepare(
        classpath: List<Path>,
        stubJars: List<Path>,
        cacheDir: Path?,
    ): Result {
        val index = readAnnotatedClasses(stubJars)
        val conflicts = findClasspathConflicts(classpath)
        val shadowWarnings = conflicts.map { it.message }
        val skipOwnersByEntry = LinkedHashMap<Path, MutableSet<String>>()
        for (conflict in conflicts) {
            skipOwnersByEntry.getOrPut(conflict.laterEntry) { LinkedHashSet() }.add(conflict.owner)
        }
        val cache = cacheDir?.let { StubMergeCache(it) }
        val presentOwners = HashSet<String>()
        val result = ArrayList<Path>(classpath.size)
        var stubbed = 0
        var cacheHits = 0
        for (entry in classpath) {
            if (!Files.exists(entry)) {
                result.add(entry)
                continue
            }
            val ownersInEntry = ownersIn(entry, index.classes.keys)
            presentOwners += ownersInEntry
            val skipOwners = skipOwnersByEntry[entry].orEmpty()
            val built: CachedResult? = if (cache != null) {
                cache.getOrBuild(entry, index.sourceJars, BUILDER_VERSION, skipOwners) {
                    buildEntryStub(entry, index.classes, skipOwners)
                }
            } else {
                buildEntryStub(entry, index.classes, skipOwners)?.let { CachedResult(it.path, false) }
            }
            if (built != null) {
                result.add(built.path)
                if (built.cacheHit) cacheHits++
                stubbed++
            } else {
                result.add(entry)
            }
        }
        val leftover = TreeMap<String, ByteArray>()
        for ((owner, bytes) in index.classes) {
            if (owner !in presentOwners || isSdkOwner(owner)) leftover[owner] = bytes
        }
        val sdkStub: Path? = if (leftover.isNotEmpty()) {
            val key = sha256OfClasses(leftover)
            if (cache != null) {
                cache.getOrBuildJar(key, "sdk-stub.jar") { writeClassesJar(leftover) }.path
            } else {
                val tmp = Files.createTempFile("xlint-sdk-stub-", ".jar")
                writeClassesJarTo(tmp, leftover)
                tmp
            }
        } else {
            null
        }
        val sortedOrigins = index.origins.entries
            .sortedBy { it.key.toAbsolutePath().normalize().toString() }
            .associate { it.toPair() }
        return Result(
            result,
            stubbed,
            index.classes.size,
            cacheHits,
            sdkStub,
            index.classes.keys,
            shadowWarnings,
            sortedOrigins,
            index.originOverrides.sorted(),
        )
    }

    private fun isSdkOwner(owner: String): Boolean =
        SDK_OWNER_PREFIXES.any { owner.startsWith(it) }

    private data class ClasspathConflict(
        val owner: String,
        val firstEntry: Path,
        val laterEntry: Path,
    ) {
        val message: String
            get() = "XLint shadow warning: duplicate class $owner in $firstEntry and $laterEntry; " +
                "keeping the first classpath occurrence"
    }

    private fun findClasspathConflicts(classpath: List<Path>): List<ClasspathConflict> {
        val seen = HashMap<String, ByteArray>()
        val owners = LinkedHashMap<String, Path>()
        val conflicts = ArrayList<ClasspathConflict>()
        for (entry in classpath) {
            if (!Files.exists(entry)) continue
            for (owner in classEntries(entry)) {
                val bytes = readClassBytes(entry, owner)
                val previous = seen[owner]
                if (previous == null) {
                    seen[owner] = bytes
                    owners[owner] = entry
                } else if (!previous.contentEquals(bytes)) {
                    conflicts.add(ClasspathConflict(owner, owners.getValue(owner), entry))
                }
            }
        }
        return conflicts
    }

    private fun classEntries(entry: Path): List<String> {
        if (Files.isDirectory(entry)) {
            val result = ArrayList<String>()
            Files.walk(entry).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".class") }
                    .forEach { file ->
                        val owner = entry.relativize(file).toString().replace('\\', '/').removeSuffix(".class")
                        if (!owner.startsWith("META-INF/") && owner != "module-info") result.add(owner)
                    }
            }
            return result.sorted()
        }
        if (entry.fileName.toString().endsWith(".aar", ignoreCase = true)) {
            val tmp = Files.createTempFile("xlint-aar-scan-", ".jar")
            try {
                ZipFile(entry.toFile()).use { zip ->
                    val classes = zip.getEntry("classes.jar") ?: return emptyList()
                    zip.getInputStream(classes).use { input ->
                        Files.copy(input, tmp, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
                return classEntries(tmp)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }
        if (!entry.fileName.toString().endsWith(".jar", ignoreCase = true) &&
            !entry.fileName.toString().endsWith(".zip", ignoreCase = true)
        ) return emptyList()
        val result = ArrayList<String>()
        ZipFile(entry.toFile()).use { zip ->
            for (ze in zip.entries()) {
                if (ze.isDirectory || !ze.name.endsWith(".class")) continue
                val owner = ze.name.removeSuffix(".class")
                if (owner.startsWith("META-INF/") || owner == "module-info") continue
                result.add(owner)
            }
        }
        return result.sorted()
    }

    private fun readClassBytes(entry: Path, owner: String): ByteArray {
        if (Files.isDirectory(entry)) return Files.readAllBytes(entry.resolve("$owner.class"))
        if (entry.fileName.toString().endsWith(".aar", ignoreCase = true)) {
            val tmp = Files.createTempFile("xlint-aar-bytes-", ".jar")
            try {
                ZipFile(entry.toFile()).use { zip ->
                    val classes = zip.getEntry("classes.jar") ?: return ByteArray(0)
                    zip.getInputStream(classes).use { input ->
                        Files.copy(input, tmp, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
                return readClassBytes(tmp, owner)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }
        ZipFile(entry.toFile()).use { zip ->
            val ze = zip.getEntry("$owner.class") ?: return ByteArray(0)
            return zip.getInputStream(ze).use { it.readAllBytes() }
        }
    }

    fun writeInputManifest(
        manifestPath: Path,
        sourceRoots: List<Path>,
        rawClasspath: List<Path>,
        result: Result,
        stubJars: List<Path>,
    ) {
        val payload = linkedMapOf(
            "sourceRoots" to sourceRoots.map { it.toAbsolutePath().normalize().toString() },
            "classpath" to rawClasspath.map { it.toAbsolutePath().normalize().toString() },
            "stubbedClasspath" to result.classpath.map { it.toAbsolutePath().normalize().toString() },
            "stubJars" to stubJars.map { it.toAbsolutePath().normalize().toString() },
            "stubJarOrigins" to result.stubJarOrigins.entries.associate {
                it.key.toAbsolutePath().normalize().toString() to it.value.marker
            },
            "stubOriginOverrides" to result.stubOriginOverrides,
            "stubOwners" to result.stubOwners.sorted(),
            "sdkStubJar" to result.sdkStubJar?.toAbsolutePath()?.normalize()?.toString(),
            "shadowWarnings" to result.shadowWarnings,
        )
        Files.createDirectories(manifestPath.toAbsolutePath().parent)
        val tmp = Files.createTempFile(manifestPath.toAbsolutePath().parent, "manifest-", ".json")
        Files.writeString(tmp, com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(payload))
        Files.move(tmp, manifestPath, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun readAnnotatedClasses(stubJars: List<Path>): AnnotatedIndex {
        val classes = TreeMap<String, ByteArray>()
        val chosen = HashMap<String, ChosenClass>()
        val jars = ArrayList<Path>()
        val origins = LinkedHashMap<Path, StubOrigin>()
        val overrides = ArrayList<String>()
        for (jar in stubJars) {
            if (!Files.isRegularFile(jar)) continue
            jars.add(jar)
            ZipFile(jar.toFile()).use { zip ->
                val origin = readStubOrigin(zip)
                origins[jar] = origin
                zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.endsWith(".class") }
                    .sortedBy { it.name }
                    .forEach { entry ->
                        val owner = entry.name.removeSuffix(".class")
                        if (owner == "module-info") return@forEach
                        val bytes = zip.getInputStream(entry).use { it.readAllBytes() }
                        val existing = chosen[owner]
                        when {
                            existing == null -> {
                                chosen[owner] = ChosenClass(bytes, origin, jar)
                                classes[owner] = bytes
                            }
                            existing.bytes.contentEquals(bytes) -> {
                                if (origin.priority > existing.origin.priority) {
                                    chosen[owner] = ChosenClass(bytes, origin, jar)
                                }
                            }
                            origin.priority > existing.origin.priority -> {
                                chosen[owner] = ChosenClass(bytes, origin, jar)
                                classes[owner] = bytes
                                overrides += "$owner: ${origin.marker} (${jar.fileName}) " +
                                    "overrode ${existing.origin.marker} (${existing.jar.fileName})"
                            }
                            origin.priority < existing.origin.priority -> {
                                overrides += "$owner: kept ${existing.origin.marker} " +
                                    "(${existing.jar.fileName}) over lower-priority ${origin.marker} " +
                                    "(${jar.fileName})"
                            }
                            else -> throw IllegalStateException(
                                "Shadow conflict: class $owner is present in multiple stub jars " +
                                    "with different bytecode under the same origin " +
                                    "(${existing.jar.fileName} and ${jar.fileName}, origin=${origin.marker})"
                            )
                        }
                    }
            }
        }
        return AnnotatedIndex(
            classes,
            jars.sortedBy { it.toAbsolutePath().normalize().toString() },
            origins,
            overrides,
        )
    }

    private fun readStubOrigin(zip: ZipFile): StubOrigin {
        val entry = zip.getEntry(StubOrigin.MARKER_ENTRY) ?: return StubOrigin.UNKNOWN
        val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
        return StubOrigin.fromMarker(text)
    }

    private fun ownersIn(entry: Path, owners: Set<String>): Set<String> {
        if (owners.isEmpty()) return emptySet()
        return when {
            Files.isDirectory(entry) -> owners.filterTo(HashSet()) { owner ->
                Files.isRegularFile(entry.resolve("$owner.class"))
            }
            entry.fileName.toString().endsWith(".aar", ignoreCase = true) -> {
                val result = HashSet<String>()
                ZipFile(entry.toFile()).use { zip ->
                    val classes = zip.getEntry("classes.jar") ?: return@use result
                    val tmp = Files.createTempFile("xlint-aar-classes-", ".jar")
                    try {
                        zip.getInputStream(classes).use { input ->
                            Files.copy(input, tmp, StandardCopyOption.REPLACE_EXISTING)
                        }
                        result += ownersIn(tmp, owners)
                    } finally {
                        Files.deleteIfExists(tmp)
                    }
                }
                result
            }
            else -> {
                val result = HashSet<String>()
                ZipFile(entry.toFile()).use { zip ->
                    for (owner in owners) {
                        if (zip.getEntry("$owner.class") != null) result.add(owner)
                    }
                }
                result
            }
        }
    }

    private fun buildEntryStub(
        entry: Path,
        annotated: Map<String, ByteArray>,
        skipOwners: Set<String> = emptySet(),
    ): MergedStub? {
        return when {
            Files.isDirectory(entry) -> buildDirectoryStub(entry, annotated, skipOwners)
            entry.fileName.toString().endsWith(".aar", ignoreCase = true) ->
                buildAarStub(entry, annotated, skipOwners)
            entry.fileName.toString().endsWith(".jar", ignoreCase = true) ||
                entry.fileName.toString().endsWith(".zip", ignoreCase = true) ->
                buildJarStub(entry, annotated, skipOwners)
            else -> null
        }
    }

    private fun buildJarStub(
        source: Path,
        annotated: Map<String, ByteArray>,
        skipOwners: Set<String> = emptySet(),
    ): MergedStub {
        val tmp = Files.createTempFile("xlint-stub-", ".jar")
        try {
            ZipFile(source.toFile()).use { zip ->
                ZipOutputStream(Files.newOutputStream(tmp)).use { out ->
                    for (entry in zip.entries().asSequence().sortedBy { it.name }) {
                        if (entry.isDirectory) {
                            out.putNextEntry(ZipEntry(entry.name))
                            out.closeEntry()
                            continue
                        }
                        if (entry.name.endsWith(".class") &&
                            entry.name.removeSuffix(".class") in skipOwners
                        ) continue
                        val bytes = if (entry.name.endsWith(".class")) {
                            val owner = entry.name.removeSuffix(".class")
                            annotated[owner] ?: zip.getInputStream(entry).use { it.readAllBytes() }
                        } else {
                            zip.getInputStream(entry).use { it.readAllBytes() }
                        }
                        val outEntry = ZipEntry(entry.name)
                        outEntry.time = 0L
                        out.putNextEntry(outEntry)
                        out.write(bytes)
                        out.closeEntry()
                    }
                }
            }
            return MergedStub(tmp)
        } catch (t: Throwable) {
            Files.deleteIfExists(tmp)
            throw t
        }
    }

    private fun buildDirectoryStub(
        source: Path,
        annotated: Map<String, ByteArray>,
        skipOwners: Set<String> = emptySet(),
    ): MergedStub {
        val tmp = Files.createTempDirectory("xlint-stub-dir-")
        try {
            Files.walk(source).use { stream ->
                stream.filter { Files.isRegularFile(it) }.sorted().forEach { file ->
                    val rel = source.relativize(file).toString().replace('\\', '/')
                    if (rel.endsWith(".class") && rel.removeSuffix(".class") in skipOwners) return@forEach
                    val target = tmp.resolve(rel)
                    target.parent?.let(Files::createDirectories)
                    val bytes = if (rel.endsWith(".class")) {
                        val owner = rel.removeSuffix(".class")
                        annotated[owner] ?: Files.readAllBytes(file)
                    } else {
                        Files.readAllBytes(file)
                    }
                    Files.write(target, bytes)
                }
            }
            return MergedStub(tmp)
        } catch (t: Throwable) {
            deleteRecursively(tmp)
            throw t
        }
    }

    private fun buildAarStub(
        source: Path,
        annotated: Map<String, ByteArray>,
        skipOwners: Set<String> = emptySet(),
    ): MergedStub {
        val tmp = Files.createTempFile("xlint-stub-", ".aar")
        try {
            ZipFile(source.toFile()).use { zip ->
                ZipOutputStream(Files.newOutputStream(tmp)).use { out ->
                    for (entry in zip.entries().asSequence().sortedBy { it.name }) {
                        if (entry.isDirectory) {
                            out.putNextEntry(ZipEntry(entry.name))
                            out.closeEntry()
                            continue
                        }
                        val bytes = if (entry.name == "classes.jar") {
                            val classesIn = Files.createTempFile("xlint-aar-in-", ".jar")
                            try {
                                zip.getInputStream(entry).use { input ->
                                    Files.copy(input, classesIn, StandardCopyOption.REPLACE_EXISTING)
                                }
                                val merged = buildJarStub(classesIn, annotated, skipOwners).path
                                Files.readAllBytes(merged).also { Files.deleteIfExists(merged) }
                            } finally {
                                Files.deleteIfExists(classesIn)
                            }
                        } else {
                            zip.getInputStream(entry).use { it.readAllBytes() }
                        }
                        val outEntry = ZipEntry(entry.name)
                        outEntry.time = 0L
                        out.putNextEntry(outEntry)
                        out.write(bytes)
                        out.closeEntry()
                    }
                }
            }
            return MergedStub(tmp)
        } catch (t: Throwable) {
            Files.deleteIfExists(tmp)
            throw t
        }
    }

    private fun writeClassesJar(classes: Map<String, ByteArray>): Path {
        val tmp = Files.createTempFile("xlint-sdk-stub-", ".jar")
        writeClassesJarTo(tmp, classes)
        return tmp
    }

    private fun writeClassesJarTo(path: Path, classes: Map<String, ByteArray>) {
        ZipOutputStream(Files.newOutputStream(path)).use { out ->
            for ((owner, bytes) in classes) {
                val entry = ZipEntry("$owner.class")
                entry.time = 0L
                out.putNextEntry(entry)
                out.write(bytes)
                out.closeEntry()
            }
        }
    }

    private fun sha256OfClasses(classes: Map<String, ByteArray>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for ((owner, bytes) in classes) {
            digest.update(owner.toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
            digest.update(bytes)
            digest.update(0)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Path(path: Path): String {
        if (Files.isRegularFile(path)) return sha256File(path)
        val digest = MessageDigest.getInstance("SHA-256")
        Files.walk(path).use { stream ->
            stream.filter { Files.isRegularFile(it) }
                .sorted()
                .forEach { file ->
                    val rel = path.relativize(file).toString().replace('\\', '/')
                    digest.update(rel.toByteArray(StandardCharsets.UTF_8))
                    digest.update(0)
                    digest.update(sha256File(file).toByteArray(StandardCharsets.UTF_8))
                    digest.update(0)
                }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private data class MergedStub(val path: Path)

    private data class CachedResult(val path: Path, val cacheHit: Boolean)

    private class StubMergeCache(private val root: Path) {
        init {
            Files.createDirectories(root)
        }

        fun getOrBuild(
            source: Path,
            stubJars: List<Path>,
            version: String,
            skipOwners: Set<String>,
            build: () -> MergedStub?,
        ): CachedResult? {
            val key = keyFor(source, stubJars, version, skipOwners)
            val name = if (Files.isDirectory(source)) "classes" else source.fileName.toString()
            val target = root.resolve(key).resolve(name)
            if (Files.exists(target)) return CachedResult(target, cacheHit = true)
            val built = build() ?: return null
            val entryDir = root.resolve(key)
            Files.createDirectories(entryDir)
            return try {
                Files.move(built.path, target, StandardCopyOption.ATOMIC_MOVE)
                CachedResult(target, cacheHit = false)
            } catch (_: Exception) {
                try {
                    Files.move(built.path, target, StandardCopyOption.REPLACE_EXISTING)
                    CachedResult(target, cacheHit = false)
                } catch (e: IOException) {
                    runCatching { deleteRecursively(built.path) }
                    if (Files.exists(target)) CachedResult(target, cacheHit = true) else throw e
                }
            }
        }

        private fun keyFor(
            source: Path,
            stubJars: List<Path>,
            version: String,
            skipOwners: Set<String>,
        ): String {
            val keyMaterial = buildString {
                append(version).append('\n')
                append(sha256Path(source)).append('\n')
                for (jar in stubJars) append(sha256File(jar)).append('\n')
                for (owner in skipOwners.sorted()) append("skip:").append(owner).append('\n')
            }
            return sha256Hex(keyMaterial)
        }

        fun getOrBuildJar(key: String, fileName: String, build: () -> Path): CachedResult {
            val target = root.resolve(key).resolve(fileName)
            if (Files.isRegularFile(target)) return CachedResult(target, cacheHit = true)
            val built = build()
            val dir = root.resolve(key)
            Files.createDirectories(dir)
            try {
                Files.move(built, target, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                try {
                    Files.move(built, target, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: Exception) {
                    runCatching { Files.deleteIfExists(built) }
                    if (Files.isRegularFile(target)) return CachedResult(target, cacheHit = true)
                    throw IOException("Unable to store $fileName in $target")
                }
            }
            return CachedResult(target, cacheHit = false)
        }

        private fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
