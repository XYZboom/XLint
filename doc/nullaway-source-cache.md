# NullAway source snapshot cache and dependency source analysis

**Document type: developer documentation.** End-user instructions live in the root
[README](../README.md). This document describes implementation boundaries, cache format,
task orchestration, and known limitations for XLint maintainers.

## 1. Goals and scope

The Gradle-only `nullaway` pipeline produces XAP snapshots by compiling Java sources with
NullAway and AnnotatorScanner and converting the annotated class files. Source analysis is
expensive because NullAwayAnnotator repeatedly invokes the target build command.

The cache layer avoids repeating this work when the analyzed source identity and analyzer
configuration have not changed:

- project source: local git repository path + commit;
- dependency source: Maven source JAR (`group:artifact:version:sources` + SHA-256);
- reserve for future source kinds: remote git URL + resolved commit SHA.

The Gradle plugin also recursively inspects the resolved dependency graph. Dependencies with a
resolvable sources JAR are treated as open-source and analyzed from source; dependencies without
a sources JAR are left to the existing bytecode JarInfer backend.

Non-goals for this iteration:

- No Maven plugin frontend exists in this repository yet.
- The `nullaway` backend remains Gradle-only and is not registered in the CLI backend registry.
- No replacement for JarInfer on binary-only dependencies.
- No remote git dependency analysis wiring in the Gradle plugin yet; the core resolver and
  materializer exist in `xlint-nullability-model` for the follow-up task.

## 2. Cache location and identity

### Default path

The default cache root is:

```text
${user.home}/.xlint/nullaway-source-models/
```

`user.home` is read with `System.getProperty("user.home")` and resolved with
`Path.of(...)`; the code never expands or hardcodes `~`, so Linux, macOS and Windows use their
platform home directory correctly. The cache is deliberately not placed in a Maven local
repository.

Each entry lives under `<cache-root>/<sha256(cacheKey)>/` and contains:

- `metadata.json`: source identity, fingerprint, snapshot SHA-256;
- `snapshot.json`: XAP `NullabilitySnapshot` JSON.

### Source identities

| Source kind | Cache key |
| --- | --- |
| Local git | `local:<canonical git root>:<resolved commit>` |
| Remote git | `remote:<normalized credential-free URL>:<commit SHA>` |
| Maven source JAR | `maven:<group>:<artifact>:<version>:sources:<source-jar-sha256>` |

Code locations:

- `xlint-gradle-plugin/src/main/kotlin/io/github/xyzboom/xlint/gradle/NullAwaySourceCache.kt`
  implements the Gradle plugin cache and local git identity (`NullAwayLocalGitIdentity`).
- `xlint-nullability-model/src/main/kotlin/com/github/tnoalex/runner/DependencySourceSnapshotCache.kt`
  holds the equivalent shared cache/key primitives used by nullability tools and workers,
  including remote git and Maven source identities, resolver, and materializer.
- The Gradle plugin is an independent included build (`xlint-gradle-plugin/settings.gradle.kts`)
  and currently keeps its cache implementation self-contained. Keep both implementations and
  their metadata/cache formats in sync when the cache format changes.

Local source caching requires a clean git worktree (`git status --porcelain` empty). Dirty or
non-git trees bypass the cache instead of storing an entry that records only `HEAD`. The key uses
the repository root path so equivalent subproject paths share a repository identity.

### Analyzer fingerprint

Source identity alone is insufficient. Stored metadata includes a canonical fingerprint covering:

- XAP protocol version;
- NullAway, NullAwayAnnotator and Error Prone versions;
- JDK version;
- analysis configuration (annotation names, initializer, language level, build command);
- snapshot converter implementation digest and annotator classpath content digest.

The local project source fingerprint deliberately does not include XLint's whole tool JAR or
XLint analysis classes. Those are snapshot consumers; rebuilding XLint with unchanged analysis
inputs must not invalidate cached project snapshots. The converter digest covers only
`NullAwayAnnotatorSnapshotConverter` and the snapshot protocol/model classes whose code can
affect the JSON output.

A changed fingerprint is a miss; the stale entry is replaced atomically on the next successful
store. For generated dependency harnesses the fingerprint additionally includes the dependency
coordinate, source JAR path, resolved compile classpath, and the same converter digest. The
source JAR content digest is part of the cache identity key.

Known fingerprint limitations for maintainers:

- local project build files and configuration are covered by the git commit identity plus
  `buildCommand`; an init script referenced by `buildCommand` from outside the repository is
  not separately hashed;
- local project `nullAwayVersion` and `errorProneVersion` are placeholders
  (`target-build-configured`) because the real versions are supplied by the target build
  configuration covered by the source commit and `buildCommand`;
- the converter digest intentionally covers converter/protocol semantics, not runtime/serialization
  support libraries: Gson only affects JSON serialization bytes; ASM participates in class-file
  annotation decoding but is excluded under the functional-nullability-facts criterion as an
  explicitly accepted residual assumption;
- the shared `SourceAnalysisFingerprint` in `xlint-nullability-model` remains a separate
  seven-field schema; the Gradle plugin's six-field `NullAwaySourceCacheFingerprint` format is
  what this document describes.

## 3. Cache storage behavior

- Writes happen in a temporary directory under the cache root and are moved into place with
  `ATOMIC_MOVE` where supported.
- If an old entry with a different fingerprint exists, it is moved to a temporary backup before
  the new entry is installed; the backup is deleted after success and restored on failure.
- Lookup validates metadata parsing, cache key, fingerprint, snapshot SHA-256, and minimal XAP
  shape (`protocolVersion == "0.1"` and a `facts` array). Missing, malformed or corrupt entries
  are misses.
- No credentials, auth headers or tokens are written to metadata. Remote URL normalization strips
  user-info before deriving a key.
- Successful snapshots only are cached; failed or empty source analyses are not stored.

## 4. Gradle project source integration

Relevant tasks/classes:

- `NullAwayAnnotateTask`: resolves local git identity, checks the cache before copying the
  project or running the configured `buildCommand`; a hit logs a cache-hit message and leaves an
  empty disposable work directory.
- `NullAwaySnapshotTask`: checks the same identity/fingerprint first, copies the cached XAP
  snapshot to the configured `snapshotFile` on a hit, otherwise converts annotated classes and
  stores the resulting snapshot in the cache.
- `NullAwayGradleSupport`: registers cache properties on both tasks, computes the shared
  fingerprint provider, and passes `cacheDir`/`useCache`.

Relevant extension properties on `xlint.nullAwayAnnotator`:

- `cacheDir` (default `${user.home}/.xlint/nullaway-source-models`);
- `useCache` (default `true`);
- `dependencySourceAnalysis` (default `true`);
- `dependencySourceSnapshotDir` (default `build/nullaway-annotator/dependency-sources`).

Verification performed with a git-initialized Javalin Gradle harness:

- First run: `NullAwayAnnotator cache miss`, nested `compileJava` runs, snapshot stored under
  `~/.xlint/nullaway-source-models/<hash>/`.
- Second run: both `NullAwayAnnotator cache hit` and `NullAwayAnnotator snapshot cache hit` are
  logged; no nested `compileJava` task appears; the disposable project work directory has no
  `.class` files.

## 5. Recursive dependency source analysis

### Collection

`NullAwayDependencyCollector` (in `xlint-gradle-plugin/.../NullAwayDependencyCollector.kt`)
collects all resolved components from every project's resolvable `compileClasspath` and
`runtimeClasspath` configurations. `ResolutionResult.allComponents` already contains transitive
dependencies, so the traversal is recursive over the dependency graph.

For each `ModuleComponentIdentifier`:

- try a Gradle `ArtifactResolutionQuery` for `JvmLibrary` + `SourcesArtifact`;
- if a sources JAR resolves, add a source entry for the task;
- otherwise add a binary-entry coordinate. Those jars remain on the normal classpath and are
  handled by the existing JarInfer backend.

Current limitations: configuration classpath union is used for all projects in the build (a
multi-project build may contain multiple versions of the same library); test-only and custom
source-set configurations are not traversed; resolution failures degrade to binary fallback.

### Analysis task

`NullAwayDependencySourcesTask` (`nullAwayDependencySources`) processes source entries:

1. Compute the Maven source identity (`group:artifact:version:sources:<sha256>`) and fingerprint.
2. On cache hit, copy the cached snapshot to the task output and skip compilation/analysis.
3. On miss:
   - unpack only `.java` sources (skip `module-info.java`, reject path traversal);
   - derive `NullAway:AnnotatedPackages` from package declarations;
   - write a disposable Gradle harness project (`java` + Error Prone plugin, NullAway 0.10.10,
     AnnotatorScanner 1.3.19, Error Prone core 2.27.0, jsr305), with all project binary jars on
     the compile classpath except the dependency's own binary jar;
   - run `NullAwayAnnotatorRunner` on the harness (same runner used by project analysis);
   - convert `build/classes/java/main` with `NullAwayAnnotatorSnapshotConverter` and
     `--analyzed-classes`;
   - store the snapshot in the shared cache and copy it into
     `build/nullaway-annotator/dependency-sources/`.
4. Per-dependency failures are logged and fall back to bytecode/JarInfer; a failed source
   analysis does not store a cache entry.

Harness compilation uses the Gradle executable of the running Gradle installation resolved from
`project.gradle.gradleHomeDir` (or `gradle` on PATH). It runs the same sources/annotator pipeline
as the project-level task but is isolated from the user project.

### Backend integration

`NullAwayNullabilityBackendProvider` adds the `dependencySourceFiles` option (platform path
separator) at priority `280`:

```text
400  project source snapshot
300  user librarySnapshots
280  analyzed dependency source snapshots
250  curated JDK/library models
200  JarInfer bytecode facts
```

`NullAwayGradleSupport.enrichBackendOptions` attaches JSON files from
`dependencySourceSnapshotDir` unless the user explicitly supplied `dependencySourceFiles`.
`xlintCheck` depends on `nullAwayDependencySources` when the nullaway backend, annotator, and
dependency source analysis are enabled and `buildCommand` is configured.

### Small-project verification

A small git-initialized Gradle project using `org.slf4j:slf4j-api:2.0.13` and
`com.google.code.findbugs:jsr305:3.0.2` (both with Maven Central sources JARs) plus a local
Maven module `com.acme:closed:1.0` without a sources JAR was used:

- first run: jsr305 and slf4j-api analyzed from sources (`1211 facts from 53 classes` for
  slf4j-api), snapshots stored in the cache; `com.acme:closed:1.0` logged as bytecode fallback;
- second run: both source entries and the project source snapshot hit the cache; build completed
  without compiling project source (`BUILD SUCCESSFUL in 8s`); no `compileJava` task ran.

## 6. Follow-up work

- Wire the existing remote git identity/resolver/materializer into the Gradle dependency task.
- Unify the Gradle plugin cache implementation with the shared model/tools cache once a
  publishable artifact boundary exists.
- Make the generated harness versions configurable and cover custom repositories/credentials.
- Add Maven frontend integration if/when a Maven plugin exists; CLI remains without a
  `nullaway` backend by design.
