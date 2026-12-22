# NullAway stub cache and dependency source analysis

**Document type: developer documentation.** End-user instructions live in the root
[README](../README.md).

## Goals

The Gradle NullAway pipeline produces annotated stub JARs by compiling Java sources with
NullAway and AnnotatorScanner and converting the annotated class files directly. Source analysis
is expensive because NullAwayAnnotator repeatedly invokes the target build command. Cache layers
avoid repeating this work when the analyzed content and analyzer configuration are unchanged.

There is no XAP JSON snapshot transport and no analysis-time query backend. Annotated stub JARs
are the only Java nullability artifact consumed by KAA.

## Cache locations and identity

- Gradle plugin cache: `${user.home}/.xlint/nullaway-source-models/`, overridable with
  `nullAwayAnnotator.cacheDir`. Each entry has `metadata.json` and `stub.jar`.
- Shared primitives in `xlint-nullability-model`: `DependencySourceStubCache` keyed by local git
  path+commit, normalized remote git URL+commit, or Maven source JAR coordinates+SHA-256.
- Stub merge cache and final KAA analysis cache live under the overlay cache directory
  (`XLINT_OVERLAY_CACHE_DIR` or `${user.home}/.xlint/nullability-overlays`).

Entries are written atomically in temporary directories, validated for metadata, SHA-256 and JAR
header on lookup, and rejected/rebuilt when corrupt. Source identity plus analyzer/converter
fingerprints and content hashes are part of the key; absolute paths and mtimes are not used for
the KAA analysis cache.

## Tasks

- `nullAwayAnnotate`: runs NullAwayAnnotator in a disposable project copy.
- `nullAwayStub`: packages annotated compiled classes into `stubFile` (`stub.jar`), using the
  persistent source cache.
- `nullAwayLibraryModels`: converts JSpecify JDK and NullAway library models/SDK annotations directly into an
  annotated stub JAR.
- `nullAwayDependencySources`: analyzes open-source dependency source JARs and emits one stub
  JAR per dependency under `dependencySourceStubDir`.
- `nullAwayKotlinSkeleton`: generates the Kotlin declaration skeleton JAR for the Java session.

`NullAwayGradleSupport.stubJars()` passes all produced stub JARs to the runner. The runner replaces
every direct dependency classpath entry with a merged stub copy, emits leftover annotated classes
as one SDK stub JAR, detects shadow conflicts, and writes `xlint-kaa-input-manifest.json`.

Original project sources, dependency JAR/AAR files and JDK files are never modified.
