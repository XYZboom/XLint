# <conter class="img"><img src="./doc/imgs/icon.svg"/></center> XLint

![GitHub License](https://img.shields.io/github/license/TnoAlex/XLint)

XLint is the next generation of [Eligos](https://github.com/TnoAlex/Eligos), re-architected with a new foundation for better extensibility and performance.

> **Note:** XLint is currently under active development. Not all features from Eligos have been migrated yet.

## Why XLint?

XLint inherits all code smell detection capabilities from Eligos and rebuilds them on a cleaner, modular architecture:

- **New processor pipeline** — rules are now declared via KSP annotations instead of manual registration
- **Simplified rule API** — implement `IProcessor` and add a single annotation
- **Better separation** — core analysis, rule definitions, and reporting are fully decoupled

## Migration Status

| Feature | Eligos | XLint |
|---------|--------|-------|
| CLI | ✅ | ✅ |
| Rule extension via annotations | ❌ (manual) | ✅ (KSP) |
| IntelliJ IDEA Plugin | ✅ | 🚧 (coming soon) |
| New rule API | ❌ | ✅ |
| All original code smells | ✅ | ✅ (see below) |

## Supported Code Smells

XLint currently detects the same set of code smells as Eligos:

<table>
    <tr align="center">
        <td><b>Type</b></td>
        <td><b>Label</b></td>
        <td><b>Description</b></td>
    </tr>
    <tr>
        <td>Circular References</td>
        <td>🟨</td>
        <td>Two or more classes or files have interdependencies that form a closed loop</td>
    </tr>
    <tr>
        <td>Excessive Parameters</td>
        <td>🟨</td>
        <td>A method has too many arguments</td>
    </tr>
    <tr>
        <td>Unused Import</td>
        <td>🟨</td>
        <td>Classes, attributes, methods, or packages that have been imported into a file, but have never been used</td>
    </tr>
    <tr>
        <td>Complex Method</td>
        <td>🟨</td>
        <td>The complexity of the loop is too large</td>
    </tr>
    <tr>
        <td>Provide Immutable Collection</td>
        <td>🟩</td>
        <td>Kotlin provides immutable collection types when Java calls Kotlin's API</td>
    </tr>
    <tr >
        <td>Internal Exposed</td>
        <td>🟩</td>
        <td>Java exposes Kotlin internal declarations as public</td>
    </tr>
    <tr>
        <td>Uncertain Nullable Platform Expression Usage</td>
        <td>🟩</td>
        <td>Kotlin locally calls a Java method that returns a null-agnostic type, and uses this result directly in a Kotlin method that expects completely non-null arguments</td>
    </tr>
    <tr>
        <td>Uncertain Nullable Platform Caller</td>
        <td>🟩</td>
        <td>Call a method or access a property whose caller expression type is a platform type in Kotlin</td>
    </tr>
    <tr>
        <td>Nullable Passed To Platform Parameter</td>
        <td>🟩</td>
        <td>Kotlin passed a nullable parameter to a Java method which takes a platform parameter</td>
    </tr>
   <tr>
       <td>Uncertain Nullable Platform Type In Property</td>
       <td>🟩</td>
       <td>Kotlin calls a null-agnostic Java method or property and uses this value as the return value of the getter for a class property</td>
    </tr>
    <tr>
        <td>Non JVMStatic Companion Function</td>
        <td>🟩</td>
        <td>Public functions in a companion object must be annotated with @JvmStatic to be exposed as a static method. Without the annotation, these functions are only available as instance methods on a static Companion field</td>
    </tr>
    <tr>
        <td>Non JVMField Companion Value</td>
        <td>🟩</td>
        <td>Public, non-const properties which are effective constants in a companion object must be annotated with @JvmField to be exposed as a static field</td>
    </tr>
    <tr>
        <td>Incomprehensible JavaFacade Name</td>
        <td>🟩</td>
        <td>When a file contains top-level functions or properties, always annotate it with @file:JvmName("Foo") to provide a nice name. By default, top-level members in a file MyClass.kt will end up in MyClassKt which is unappealing and leaks the language as an implementation detail</td>
    </tr>
    <tr>
        <td>Ignored Exception</td>
        <td>🟩</td>
        <td>Functions which can throw checked exceptions should document them with @Throws. Runtime exceptions should be documented in KDoc. Be mindful of the APIs a function delegates to as they may throw checked exceptions which Kotlin otherwise silently allows to propagate</td>
    </tr>
    <tr >
        <td>When Instead Of Cascade If</td>
        <td>🟪</td>
        <td>If statements with too many branches should be replaced with when statements</td>
    </tr>
    <tr >
        <td>Implicit Single Expression Function</td>
          <td>🟪</td>
        <td>Kotlin's one-expression method returns a value of type other than Unit, but does not specify the return type</td>
    </tr>
    <tr >
        <td>Object Extends Throwable</td>
          <td>🟪</td>
        <td>A class decorated with Kotlin `object` inherits from Throwable</td>
    </tr>
    <tr >
        <td>Optimized Tail Recursion</td>
          <td>🟪</td>
        <td>A tail-recursive function in Kotlin does not indicate that it is tail-recursive via `tailrec`</td>
    </tr>
</table>

| Legend | Meaning |
|--------|---------|
| 🟨 | Common to both Java and Kotlin |
| 🟩 | Arises from Kotlin-Java interop |
| 🟪 | Kotlin-specific |

## Quick Start

```bash
git clone https://github.com/TnoAlex/XLint.git
cd XLint
./gradlew build
```

Find the executable CLI jar at `xlint-cli/build/libs/`.

### Docker

```bash
docker build -t xlint:1.0 .
docker run -v /path/to/project:/dist/project \
           -v /path/to/output:/dist/result \
           xlint:1.0 kotlin ./project ./result --with java
```

Prerequisites:

| Gradle | Kotlin | JDK |
|--------|--------|-----|
| 8.0+   | 2.4.x  | 17+ |

## CLI Usage

```
xlint --help
```

Key options:

| Option | Description |
|--------|-------------|
| `-w, --with` | Secondary languages (e.g., `java`) |
| `-ecp, --class-path` | Classpath for external dependencies |
| `-f, --format` | Output format: JSON, XML, HTML, TEXT |
| `-r, --rules` | Path to custom rule configuration |
| `-sl, --severity-level` | Minimum severity to report |
| `-cl, --confidence-level` | Minimum confidence to report |
| `--enable-xlint` | Use the new XLint pipeline (experimental) |
| `-nb, --nullability-backend` | Nullability backend id (`default`, `source`, `jar-infer`), optionally scoped as `jar=<id>` or `source=<id>` |
| `--nullability-backend-option` | Backend-specific `key=value` option, optionally scoped as `jar:key=value` or `source:key=value` |

### Gradle plugin

The `xlint-gradle-plugin` module provides the `io.github.xyzboom.xlint` Gradle plugin and registers the
`xlintCheck` task. It follows the KAA Quickstart plugin pattern: the plugin collects source roots,
compile/runtime classpaths, JDK/language settings, report options, and nullability backend/scope
configuration from the configured source set, writes a structured run configuration, and launches
XLint's direct core runner in a **separate JVM** via a `JavaExec` task. It does not construct or parse
XLint CLI arguments. The XLint runtime (Kotlin Analysis API/compiler/IntelliJ classes) stays in a
dedicated `xlintToolClasspath` configuration, never on the Gradle daemon's plugin classpath.
The direct core runner lives in the separate `xlint-gradle-runner` module; `xlint-cli` is not involved in
Gradle runs.

The plugin resolves its runner automatically as a dependency from the project repositories
(`com.github.tnoalex:xlint-gradle-runner:<toolVersion>`); users do not download or configure a jar:

```kotlin
plugins {
    id("java") // or kotlin("jvm")
    id("io.github.xyzboom.xlint")
}

repositories {
    mavenCentral() // or the repository containing xlint-gradle-runner
}

xlint {
    toolVersion.set("1.0-SNAPSHOT") // optional; defaults to the plugin version
    sourceSet.set("main")

    // Optional allow-list of source files to analyze. Relative paths resolve
    // against the project directory; when empty all source-set files are analyzed.
    // includeFiles.add("src/main/kotlin/com/example/Foo.kt")

    // Console diagnostics are enabled by default; report files are opt-in.
    // report {
    //     json.set(true)
    //     html.set(true)
    //     xml.set(true)
    //     text.set(true)
    //     outputDir.set(layout.buildDirectory.dir("reports/xlint"))
    // }

    nullabilityBackends.put("jar", "jar-infer")
    nullabilityBackends.put("source", "source")
    nullabilityBackendOptions.put("jar:cacheDir", layout.buildDirectory.dir("jar-infer-cache").get().asFile.absolutePath)

    // Set to true if the analysis backend needs compiled output.
    dependsOnCompile.set(false)
    // Build project-dependency artifacts before analysis (default: true).
    dependsOnDependencies.set(true)
}
```

For Android projects that apply the Android Gradle Plugin, `xlintCheck` resolves the selected
`sourceSet` (default `main`) from `android.sourceSets`, collects its Java/Kotlin source directories,
includes the Android boot classpath and the non-test variant compile/runtime classpaths (expanding
AAR `classes.jar` payloads), and wires those configurations into `xlintCheck` when
`dependsOnDependencies` is enabled.

`xlintCheck` depends by default on the tasks producing `compileClasspath` and `runtimeClasspath`
artifacts, so sibling-project JARs are built before the analyzer starts and are present in the run
configuration. Set `dependsOnDependencies.set(false)` only when all dependency artifacts are
guaranteed to exist already.

Inside this multi-project build the runner project (`:xlint-gradle-runner`) is used directly; published
plugins resolve the artifact coordinates from repositories.

```bash
./gradlew xlintCheck
```

Other extension properties include `toolVersion` (runner dependency version), `includeFiles`
(optional allow-list of source files), `nullabilityBackend` (global backend id), `confidenceLevel`,
`severityLevel`, `jdkHome`, `kotlinVersion`, `apiVersion`, and `jvmTarget`.

`report` configures console diagnostics and report files. Console diagnostics are enabled by default and print one line per issue:

```kotlin
xlint {
    report {
        console.set(true) // false to suppress console diagnostics
        json.set(true)    // JSON, XML, HTML, and TEXT are available
        html.set(true)
        // outputDir.set(layout.buildDirectory.dir("reports/xlint"))
    }
}
```

Each issue is printed as `<severity>: <absolute-file>[:<line>] <issue-name> [<content>]`. No report file
is written unless at least one format is enabled; enabled formats are written under `outputDir` (default
`build/reports/xlint`).

Maven plugin support is a planned follow-up: it should collect the same source roots, classpath, JDK,
language settings, and backend/scope options, and invoke the same structured runner in a separate JVM.
Maven implementation can follow once the Gradle extension interface stabilizes.

#### External Gradle analyzer integration

Gradle-only analyzers can be connected through the public `xlint.externalAnalyzers` container instead
of adding plugin-specific logic to XLint:

```kotlin
xlint {
    externalAnalyzers {
        register("nullaway") {
            taskName.set("nullAwaySnapshot")          // xlintCheck depends on this task
            outputFiles.from(layout.buildDirectory.file("nullaway-annotator/snapshot.json")) // inputs + {output}/{outputs}
            scope.set("source")                       // optional declaration scope
            backendId.set("nullaway")                 // build-driven NullAway backend
            backendOptions.put("file", "{output}")
        }
    }
}
```

- `taskName`: Gradle task producing the analyzer result; `xlintCheck` automatically depends on it.
- `outputFiles`: analyzer outputs; registered as task inputs and available in options via `{output}`
  (first file) and `{outputs}` (all files joined by the platform path separator).
- `scope` + `backendId`: written to the structured run configuration as the scoped/global backend id.
- `backendOptions`: written to the structured backend configuration; values may use `{output}` /
  `{outputs}`.
- Backend adapter jars can be added to the public `xlintToolClasspath` configuration; XLint discovers
  `NullabilityBackendProvider` implementations through the existing `ServiceLoader` mechanism.

#### NullAway backend (Gradle-only)

`nullaway` is a Gradle-only backend for NullAway whole-program inference results. NullAwayAnnotator
is build-driven, so it cannot be selected from the XLint CLI (`-nb`). The Gradle plugin provides
three tasks for the full pipeline:

- `nullAwayAnnotate`: copies the root project into `build/nullaway-annotator/work`, runs
  NullAwayAnnotator on that disposable copy, and leaves the injected annotations in the copy's
  compiled Java classes. **The original project sources and build files are never written to.**
- `nullAwaySnapshot`: converts inferred nullability from those compiled Java classes into the XAP
  snapshot JSON file. It uses AnnotatorScanner's `class_records.tsv` to restrict results to
  analyzed classes: `@Nullable` becomes `nullable`, `@NonNull` becomes `nonNull`; unannotated
  elements are omitted (`UNKNOWN` in XAP) because NullAway's non-null-by-default convention is an
  analysis assumption, not inferred nullability. Elements annotated with `@NullUnmarked` are
  likewise left `UNKNOWN`.
- `nullAwayLibraryModels`: generates a separate XAP snapshot from NullAway's curated
  `DefaultLibraryModels` and JSpecify JDK models (`jspecify-jdk.astubx`). It is enabled by default
  via `nullAwayAnnotator.libraryModels` and is attached automatically to the `nullaway` backend;
  `xlintCheck` depends on it whenever the backend uses `nullaway`.
- `nullAwayDependencySources`: recursively walks the resolved project dependency graph. If a
  dependency has a resolvable `sources` JAR, it unpacks and analyzes that source with
  NullAwayAnnotator; if no source JAR is available (e.g. a proprietary binary dependency), that
  dependency is left to the existing bytecode `jarInfer` fallback. This task is enabled by default
  via `nullAwayAnnotator.dependencySourceAnalysis` and its snapshots are attached automatically
  when the `nullaway` backend is used.

The target project's JavaCompile tasks must be configured with NullAway (>= 0.10.10) and
AnnotatorScanner (>= 1.3.6), with their config files under the fixed paths
`build/nullaway-annotator/annotator/nullaway.xml` and
`build/nullaway-annotator/annotator/scanner.xml` relative to the project applying the plugin.
NullAwayAnnotator's own configuration is owned by the copied project; no user source is edited.

```kotlin
xlint {
    nullAwayAnnotator {
        enabled.set(true)
        buildCommand.set("./gradlew compileJava")
    }
    externalAnalyzers {
        register("nullaway") {
            taskName.set("nullAwaySnapshot")
            outputFiles.from(layout.buildDirectory.file("nullaway-annotator/snapshot.json"))
            scope.set("source")
            backendId.set("nullaway")
            backendOptions.put("file", "{output}")
        }
    }
}
```

`nullAwayAnnotator` options include `enabled` (default `true`; Java source analysis is on by default
and `xlintCheck` automatically depends on `nullAwaySnapshot` when `nullaway` is used and
`buildCommand` is configured), `version` (default `1.3.19`), `nullableAnnotation`
(default `javax.annotation.Nullable`), `initializer`, `suppressRemainingErrors` (default `false`;
when enabled, passes `-sre` with `suppressRemainingAnnotation`), `suppressRemainingAnnotation`,
`languageLevel`, `outputDir`, `snapshotFile`, `classesDirs` (defaults to all `main` source-set
Java class directories in the build; class directories outside the project root are used as-is),
`jarInfer` (default `true`), `jarInferCacheDir`, `libraryModels` (default `true`),
`libraryModelsSnapshotFile` (default `build/nullaway-annotator/library-models.json`),
`librarySnapshots` (additional user-provided snapshots), `cacheDir` (default
`~/.xlint/nullaway-source-models`, resolved from `user.home` so it is cross-platform), `useCache`
(default `true`), `dependencySourceAnalysis` (default `true`), and `dependencySourceSnapshotDir`
(default `build/nullaway-annotator/dependency-sources`).
The file format is the `NullabilitySnapshot` JSON shown in
[the XAP specification](doc/analysis_protocol.md#snapshot-files).

The Gradle-only `nullaway` backend composes multiple fact sources into one model with deterministic
priority: the project source snapshot (400), optional `librarySnapshots` files for user-provided
JDK/library models or JetBrains external annotations (300), analyzed open-source dependency source
snapshots (`dependencySourceFiles`, 280), automatic `libraryModels` facts (250), and classpath
JAR/AAR facts from the existing JarInfer service (`jarInfer`, 200). Explicit
`backendOptions` values (`libraryFiles`, `dependencySourceFiles`, `libraryModelFiles`, `jarInfer`)
override the `xlint.nullAwayAnnotator` defaults. When a Gradle external analyzer selects `nullaway` for the
`source` scope and no `jar` backend was configured explicitly, the plugin uses the same composite
`nullaway` backend for the `jar` scope as well. Set `jarInfer.set(false)` to disable classpath JAR
analysis, or configure an explicit `jar` backend to override it. If both the
`xlint.nullAwayAnnotator` extension properties and an external analyzer's `backendOptions` specify
the same option (for example `jarInfer` or `libraryFiles`), the explicit `backendOptions` value wins.

Facts are matched by JVM signature (`owner`, `name`, `descriptor`) and element (`return`,
`parameter` with index, or `field`). An explicitly configured snapshot file that is missing or
unreadable fails fast; malformed JSON, incompatible protocol versions, unsupported properties, and
invalid values are reported as warnings and ignored, and valid `unknown` facts are treated as
omitted. All unmatched declarations remain `UNKNOWN` and keep XLint's platform-type fallback.
`SnapshotFileAdapter` is a reusable adapter; NullAwayAnnotator is the current backend using it, and
Checker Framework WPI or other tools can provide their own adapter/backend as needed.

#### Source snapshot cache and recursive dependency sources

The Gradle `nullaway` pipeline caches source-analysis snapshots under
`~/.xlint/nullaway-source-models` by default (resolved from the JVM `user.home` property, not a
literal `~`, so it works on Linux, macOS and Windows). The cache is shared by the project source
snapshot and dependency source snapshots; the location can be overridden with
`nullAwayAnnotator.cacheDir` and disabled with `useCache.set(false)`.

Cache keys are immutable source identities:

- local git project/dependency: canonical repository path + `git rev-parse HEAD`;
- remote git source: normalized repository URL + resolved commit SHA;
- Maven source JAR: `group:artifact:version:sources` + source JAR SHA-256.

The cache also records an analyzer/JDK/configuration/classpath fingerprint; changing it invalidates
the entry. Cache writes are atomic, corrupt or partial entries are treated as misses, and no
credentials are stored. Local source trees with uncommitted changes bypass the cache instead of
producing a key that only records the commit.

On a cache hit, `nullAwayAnnotate` skips copying the project and running the nested build command,
and `nullAwaySnapshot` copies the cached snapshot instead of reconverting classes. On a cache miss,
the first run compiles and analyzes the source; subsequent starts with the same source commit and
configuration reuse the cached snapshot without recompiling. The same behavior applies per
dependency source in `nullAwayDependencySources`.

For dependencies, the plugin resolves the project's compile/runtime dependency graph recursively
(including transitive dependencies). A dependency with a resolvable `sources` JAR is treated as
open-source and analyzed in a disposable generated Gradle harness; a dependency without a sources
JAR is logged as a bytecode fallback and remains covered by `jarInfer`. The first recursive run can
be slow because every open-source dependency source is compiled and analyzed; start with a small
project to validate, and disable the feature with `nullAwayAnnotator.dependencySourceAnalysis.set(false)`
if needed. This cache is currently part of the Gradle plugin only; the `nullaway` backend remains
Gradle-only and is not available from the CLI, and no Maven plugin integration exists yet.

See [doc/nullaway-source-cache.md](doc/nullaway-source-cache.md) for the developer design and
implementation details.

### JarInfer backend

`jar-infer` is an optional backend for Java/JVM bytecode in JAR/AAR classpath entries. XLint starts
its own query-service JVM (`xlint-jar-infer-service`), which embeds
[NullAway JarInfer](https://github.com/uber/NullAway/tree/master/jar-infer) (`jar-infer-lib`, WALA),
analyzes the requested archives in-process, parses the annotated output archives, and returns nullability
facts. Communication follows the XLint Analysis Protocol (XAP: JSON-RPC 2.0 with LSP-style
`Content-Length` framing) and is implemented with LSP4J. XLint itself only orchestrates the XAP session
and consumes the returned facts. One service process handles multiple classpath JAR/AAR analyses, so
XLint does not repeatedly restart a JVM/WALA process for every JAR. The analyzed project itself does not
need to be buildable.

```bash
xlint --enable-xlint -nb jar=jar-infer \
  --nullability-backend-option jar:cacheDir=/path/to/cache \
  -ecp /path/to/library.jar kotlin /path/to/sources /path/to/output
```

Input JAR/AAR files are discovered automatically from the existing classpath (`-ecp/--class-path` or the
future Gradle plugin classpath); do not specify an input JAR option. Supported backend options are
`cacheDir` (processed archive cache, default `${java.io.tmpdir}/xlint-jar-infer`), `package` (optional
JarInfer package filter), `java` (optional Java executable for the service JVM), and `serviceClasspath`
(optional service classpath override for plugin/classloader environments). Scope options with `jar:` when
selecting the backend with `jar=jar-infer`; use them unscoped when selecting `jar-infer` as the global
backend. If the service cannot start or JarInfer cannot infer a declaration, XLint keeps returning
`UNKNOWN` and preserves the existing platform-type behavior.

## Extending XLint

XLint offers a simpler rule development experience through KSP-based annotation processing:

```kotlin
@Processor
class MyProcessor : IProcessor {
    override fun process(file: VirtualFile, context: ProcessorContext) {
        // your analysis logic
        context.reportIssue(MyIssue(affectedFiles))
    }
}
```

No manual service registration needed — the `@Processor` annotation is picked up automatically.

For the classic API (compatible with Eligos), see [Execution Process](./doc/execution_process.md).

---

*XLint is the successor of [Eligos](https://github.com/TnoAlex/Eligos), built from the ground up for the next generation of Kotlin static analysis.*