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

### Gradle plugin

The `xlint-gradle-plugin` module provides the `io.github.xyzboom.xlint` Gradle plugin and registers the
`xlintCheck` task. It follows the KAA Quickstart plugin pattern: the plugin collects source roots,
compile/runtime classpaths, JDK/language settings, report options, and annotated stub JARs from the configured source set, writes a structured run configuration, and launches
XLint's direct core runner in a **separate JVM** via a `JavaExec` task. It does not construct or parse
XLint CLI arguments. The XLint runtime (Kotlin Analysis API/compiler/IntelliJ classes) stays in a
dedicated `xlintToolClasspath` configuration, never on the Gradle daemon's plugin classpath.
The direct core runner lives in the separate `xlint-runner` module; `xlint-cli` is not involved in
Gradle runs.

The plugin resolves its runner automatically as a dependency from the project repositories
(`io.github.xyzboom:xlint-runner:<toolVersion>`); users do not download or configure a jar:

```kotlin
plugins {
    id("java") // or kotlin("jvm")
    id("io.github.xyzboom.xlint")
}

repositories {
    mavenCentral() // or the repository containing xlint-runner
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

Inside this multi-project build the runner project (`:xlint-runner`) is used directly; published
plugins resolve the artifact coordinates from repositories.

```bash
./gradlew xlintCheck
```

Other extension properties include `toolVersion` (runner dependency version), `includeFiles`
(optional allow-list of source files), `confidenceLevel`,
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

Maven support is provided by the `xlint-maven-plugin` module
(`io.github.xyzboom:xlint-maven-plugin`). Its `xlint:check` goal collects Maven source roots,
classpath and project defaults, writes the shared `xlint-run.json` contract and invokes the same
`io.github.xyzboom:xlint-runner` in a separate JVM. See `xlint-maven-plugin/README.md`.

#### Annotated stub pipeline

Java nullability reaches KAA only as JSpecify-annotated class stubs. There is no analysis-time
query backend, no scoped backend routing, and no snapshot/JSON wire protocol.

The Gradle plugin registers these tasks:

- `nullAwayAnnotate`: copies the root project into `build/nullaway-annotator/work`, runs
  NullAwayAnnotator on that disposable copy, and leaves injected annotations in the copy's
  compiled Java classes. Original project sources and build files are never written to.
- `nullAwayStub`: repackages those annotated compiled classes into an annotated stub JAR
  (`nullAwayAnnotator.stubFile`, default `build/nullaway-annotator/stub.jar`).
- `nullAwayLibraryModels`: converts JSpecify JDK models and NullAway library models/SDK annotations
  directly into an annotated stub JAR (`nullAwayAnnotator.libraryModelsStubFile`, default
  `build/nullaway-annotator/library-models-stub.jar`).
- `nullAwayDependencySources`: analyzes open-source dependency source JARs with NullAwayAnnotator
  and emits one annotated stub JAR per dependency. Binary-only dependencies remain unannotated
  platform types; no guesses are made.
- `nullAwayKotlinSkeleton`: generates the Kotlin declaration skeleton JAR consumed by the Java
  analysis session for mixed Kotlin/Java projects.

Every direct dependency classpath entry is replaced by a merged stub copy before KAA runs. Annotated
owners that are not present in any classpath entry (for example JDK bootstrap classes) are emitted
as one extra SDK stub JAR and attached to the KAA SDK module before the JDK roots, never duplicated
on the dependency classpath. Original JAR/AAR/class directories and JDK files are never mutated.
Conflicting duplicate classes fail with an actionable shadow diagnostic.

The runner emits `xlint-kaa-input-manifest.json` in the report directory containing source roots,
original classpath, stubbed classpath, stub JARs, stub owners, and the SDK stub JAR. Unknown or
missing facts stay platform types.

`nullAwayAnnotator` options include `enabled`, `version`, `nullableAnnotation`, `initializer`,
`suppressRemainingErrors`, `suppressRemainingAnnotation`, `languageLevel`, `outputDir`, `stubFile`,
`libraryModels`, `libraryModelsStubFile`, `libraryStubs` (additional annotated stub JARs),
`useCache`, `dependencySourceAnalysis`, and `dependencySourceStubDir`.

#### Cache reuse

Stage caches are content-addressed and independent:

- NullAwayAnnotator project/dependency analysis caches annotated stub JARs under
  `~/.xlint/nullaway-source-models` (override with `nullAwayAnnotator.cacheDir`). Entries are keyed
  by source identity/fingerprint and validate metadata, SHA-256, and JAR header before reuse.
- Final KAA analysis caches results and console output under `<overlay cache>/kaa-analysis`; keys
  use content hashes of sources, classpath, stub JARs, stub owners, and analysis configuration, so
  one changed Kotlin source only invalidates dependent inputs. Absolute paths and mtimes are not
  part of the key.
- Stub merging caches merged classpath entries under the overlay cache directory.

Cache writes are atomic; corrupt entries are rejected and rebuilt. Gradle tasks are cacheable
where their declared inputs are complete. Do not delete valid caches as a debugging shortcut.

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