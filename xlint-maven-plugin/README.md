# XLint Maven Plugin

Runs XLint from Maven using the same structured runner and annotated-stub
pipeline as the Gradle integration.

The plugin collects Maven compile source roots and classpaths, writes the shared
`xlint-run.json` contract (`io.github.xyzboom:xlint-runner-api`) and launches
`io.github.xyzboom:xlint-runner` in a separate JVM. The runner builds annotated
stub copies of every direct dependency classpath entry, merges the supplied stub
JARs, and writes `xlint-kaa-input-manifest.json` alongside the reports.

## Usage

The published plugin declares `io.github.xyzboom:xlint-runner` as a runtime
plugin dependency. It can also be overridden with `<runnerJar>`,
`-Dxlint.runner.jar=...` or `XLINT_RUNNER_JAR=...`.

```xml
<plugin>
  <groupId>io.github.xyzboom</groupId>
  <artifactId>xlint-maven-plugin</artifactId>
  <version>1.0-SNAPSHOT</version>
  <configuration>
    <formats>
      <format>JSON</format>
    </formats>
  </configuration>
  <executions>
    <execution>
      <id>xlint</id>
      <phase>verify</phase>
      <goals>
        <goal>check</goal>
      </goals>
    </execution>
  </executions>
</plugin>
```

Or invoke the goal directly after compilation:

```bash
mvn compile io.github.xyzboom:xlint-maven-plugin:1.0-SNAPSHOT:check
```

Reports go to `target/reports/xlint/`, the runner config is
`target/xlint-run.json`, and the KAA input manifest is
`target/reports/xlint-kaa-input-manifest.json`.

## Inputs and defaults

- `sourceRoots`: defaults to Maven compile source roots plus `src/main/kotlin`
  and `src/main/java`; explicitly configured roots must exist.
- `classpath`: compile and runtime classpath entries, plus `target/classes` when
  present.
- `jvmTarget`: defaults from `maven.compiler.release`, `maven.compiler.target`,
  `jdk.version`, or `java.version`.
- `stubJars`: additional annotated stub JARs merged into the classpath.
- `libraryModels` (default `true`): generates and attaches curated NullAway
  library models as an annotated stub JAR before analysis.
- `-Dxlint.skip=true` skips the goal.

## NullAway library models

Generate the curated library-models stub JAR as a standalone goal:

```bash
mvn io.github.xyzboom:xlint-maven-plugin:1.0-SNAPSHOT:library-models
```

The output defaults to `target/nullaway-annotator/library-models-stub.jar`.
`xlint:check` generates this file automatically unless `libraryModels` is false;
for custom inputs generate it separately and disable automatic generation or
pass the file through `stubJars`.

## Multi-module builds

The goal is non-aggregating and runs once per module. Modules without source
roots are skipped automatically; every analyzed module writes its own config,
manifest, and report under that module's `target/`.
