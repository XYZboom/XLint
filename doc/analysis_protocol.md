# XLint Analysis Protocol (XAP) — v0.1

## Status

Draft. This document defines the minimal interface between XLint and an
external (or in-process) code-analysis backend. The initial property is Java
nullability; the message shape is language-neutral so other languages and
properties can be added later.

## Goal

XLint analyzes Java-Kotlin interop code smells. Some rules need to know whether
a Java declaration can be `null`, but the Kotlin Analysis API exposes only a
platform/flexible type when the declaration has no recognized nullability
annotation.

The goal of this protocol is to let XLint consume nullability facts from a
replaceable backend while preserving existing behavior when the backend has no
confident answer:

```text
nullable | nonNull | unknown
```

`unknown` is a normal result, not an error. XLint must fall back to its existing
platform-type behavior for `unknown`.

## Relationship to LSP

XAP reuses the following parts of the Language Server Protocol:

- JSON-RPC 2.0 messages and the LSP base-protocol framing for byte streams
  (`Content-Length` header followed by `\r\n\r\n` and the JSON body);
- the `initialize` / `initialized` / `shutdown` / `exit` lifecycle;
- capability negotiation through the `initialize` request and response;
- the meaning of URIs, 0-based `Position`, and `Range`;
- the optional `$/cancelRequest` convention.

XAP does **not** use the standard LSP document-feature methods for its core
query. LSP has no structured request for nullability facts:

- `textDocument/hover` returns human-readable `MarkupContent` / `MarkedString`,
  not machine-readable facts;
- `textDocument/diagnostic` describes issues, not properties of declarations;
- `semanticTokens` and `inlayHint` are presentation-oriented;
- LSP is position-oriented, while XAP also needs symbol-oriented queries,
  including classpath symbols without source positions;
- a standard LSP server usually assumes a build/workspace configuration that
  many arbitrary projects do not have.

XAP is therefore an LSP-inspired protocol, not an LSP extension. Backends do
not have to implement LSP's `textDocument/*` methods, and existing LSP servers
are not expected to understand `xlint/*` methods.

## Transport

- JSON-RPC 2.0 object shape with `jsonrpc`, `id`, `method`, `params` and
  `result`/`error`.
- For a subprocess, use the LSP base-protocol framing on stdin/stdout: a
  `Content-Length` header, `\r\n\r\n`, and a UTF-8 JSON body.
- An in-process backend may use the same message shapes through a direct
  adapter instead of a byte stream.
- Message ordering is guaranteed on a single transport connection; requests
  may be concurrent and are identified by `id`.
- Only `initialize` is accepted before initialization completes. A server
  should reject other requests with JSON-RPC error code `-32002`.

## Lifecycle

### `initialize`

Client → server request.

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "method": "initialize",
  "params": {
    "protocolVersion": "0.1",
    "processId": null,
    "rootUri": "file:///path/to/project",
    "capabilities": {
      "analysis": {
        "properties": ["nullability"]
      }
    },
    "initializationOptions": {
      "language": "java",
      "sourceRoots": ["file:///path/to/project/src"],
      "classpath": ["file:///path/to/deps.jar"],
      "jdkHome": "file:///path/to/jdk",
      "languageLevel": 17
    }
  }
}
```

`initializationOptions` is optional. When present, its fields are:

| Field | Type | Description |
| --- | --- | --- |
| `language` | string | Language identifier, e.g. `java` |
| `sourceRoots` | string[] | Source-root URIs |
| `classpath` | string[] | Directory or JAR URIs |
| `jdkHome` | string | JDK home URI, optional |
| `languageLevel` | integer | Java language level, optional |

Server → client result:

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "result": {
    "protocolVersion": "0.1",
    "capabilities": {
      "analysisProvider": {
        "properties": ["nullability"],
        "elements": ["return", "parameter", "field"],
        "languages": ["java"],
        "supportsSnapshot": true,
        "supportsQuery": true,
        "requiresBuild": false
      }
    },
    "serverInfo": {
      "name": "xlint-java-source",
      "version": "0.1"
    }
  }
}
```

`analysisProvider` capability fields:

| Field | Type | Description |
| --- | --- | --- |
| `properties` | string[] | Supported property names; v0.1 defines `nullability` |
| `elements` | string[] | Supported element kinds (`return`, `parameter`, `field`) |
| `languages` | string[] | Supported language identifiers |
| `supportsSnapshot` | boolean | Server implements `xlint/analysis/snapshot` |
| `supportsQuery` | boolean | Server implements `xlint/analysis/query` |
| `requiresBuild` | boolean | Backend requires a target build outside the backend |

### `initialized`, `shutdown`, `exit`

- `initialized`: client → server notification, sent after a successful
  `initialize` response. No parameters.
- `shutdown`: client → server request. The server replies with `null` and
  stops accepting new work.
- `exit`: client → server notification. The server exits with status `0` if
  `shutdown` was received, otherwise with a non-zero status.

### `$/cancelRequest`

Optional. The client may send:

```json
{
  "jsonrpc": "2.0",
  "method": "$/cancelRequest",
  "params": {"id": 2}
}
```

The server should abort the in-flight request with JSON-RPC error code
`-32800` if it is still running.

## Data model

All JSON snippets below omit the surrounding `jsonrpc`/`id` envelope where the
context is clear.

### `Subject`

A subject identifies a declaration to query.

Java method:

```json
{
  "language": "java",
  "kind": "method",
  "owner": "com/example/Foo",
  "name": "bar",
  "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
}
```

- `owner` is the JVM internal name (`/` separators, no `.class` suffix).
- `name` is the method name without the JVM `<init>`/`<clinit>` spelling
  restriction; constructors use `<init>`.
- `descriptor` is the JVM method descriptor.
- `owner`, `name` and `descriptor` together identify an overload uniquely.

Java field:

```json
{
  "language": "java",
  "kind": "field",
  "owner": "com/example/Foo",
  "name": "value",
  "descriptor": "Ljava/lang/String;"
}
```

Position fallback:

```json
{
  "language": "java",
  "kind": "position",
  "uri": "file:///path/to/src/Foo.java",
  "position": {"line": 10, "character": 12}
}
```

Positions are zero-based. `character` counts UTF-16 code units, matching the
LSP default position encoding. A position subject is intended for backends
that can resolve a declaration from a source location; it may be unsupported
by symbol-only backends.

### `Element`

An element selects the part of a method subject:

```json
{"kind": "return"}
```

```json
{"kind": "parameter", "index": 0}
```

```json
{"kind": "field"}
```

`index` is zero-based. A field subject uses `{"kind": "field"}`.

### `Fact`

```json
{
  "subject": {
    "language": "java",
    "kind": "method",
    "owner": "com/example/Foo",
    "name": "bar",
    "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
  },
  "element": {"kind": "parameter", "index": 0},
  "property": "nullability",
  "value": "nullable"
}
```

`property` is a string. v0.1 defines only `nullability`.

`value` for `nullability` is one of:

| Value | Meaning |
| --- | --- |
| `nullable` | The element can be `null` |
| `nonNull` | The element cannot be `null` |
| `unknown` | The backend has no confident answer |

For primitive-typed elements, nullability is not applicable; backends may omit
such facts, and clients should treat an omitted primitive fact as `nonNull`.

## Methods

### `xlint/analysis/snapshot`

Returns all facts the backend can provide for the requested properties. This is
the preferred mode for batch analysis because XLint can load the model once and
perform rule-time lookups in memory.

Request:

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "method": "xlint/analysis/snapshot",
  "params": {
    "properties": ["nullability"]
  }
}
```

`params.properties` must contain at least one property name.

Result:

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "result": {
    "protocolVersion": "0.1",
    "facts": [
      {
        "subject": {
          "language": "java",
          "kind": "method",
          "owner": "com/example/Foo",
          "name": "bar",
          "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
        },
        "element": {"kind": "return"},
        "property": "nullability",
        "value": "nullable"
      },
      {
        "subject": {
          "language": "java",
          "kind": "method",
          "owner": "com/example/Foo",
          "name": "bar",
          "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
        },
        "element": {"kind": "parameter", "index": 0},
        "property": "nullability",
        "value": "nonNull"
      }
    ]
  }
}
```

A backend that cannot infer an element simply omits it or emits `unknown`;
clients must not invent a stronger value.

### `xlint/analysis/query`

Returns the value for one element. This is intended for incremental or
on-demand backends; bulk analysis should prefer `xlint/analysis/snapshot`.

Request:

```json
{
  "jsonrpc": "2.0",
  "id": 2,
  "method": "xlint/analysis/query",
  "params": {
    "subject": {
      "language": "java",
      "kind": "method",
      "owner": "com/example/Foo",
      "name": "bar",
      "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
    },
    "element": {"kind": "parameter", "index": 0},
    "property": "nullability"
  }
}
```

Result:

```json
{
  "jsonrpc": "2.0",
  "id": 2,
  "result": {
    "value": "nonNull"
  }
}
```

If the subject is not found or cannot be resolved, the backend must return
`{"value": "unknown"}`, not a JSON-RPC error.

## Snapshot files

The `result` object of `xlint/analysis/snapshot` is also the offline model-file
format. It can be stored as UTF-8 JSON and loaded by XLint without starting a
server:

```json
{
  "protocolVersion": "0.1",
  "facts": [
    {
      "subject": {
        "language": "java",
        "kind": "method",
        "owner": "com/example/Foo",
        "name": "bar",
        "descriptor": "(Ljava/lang/String;)Ljava/lang/String;"
      },
      "element": {"kind": "return"},
      "property": "nullability",
      "value": "nullable"
    }
  ]
}
```

Build-driven tools such as NullAwayAnnotator or Checker Framework whole-program
inference only need a converter to this format; they are not required to
implement a server.

The Gradle plugin exposes a `nullaway` backend that uses `SnapshotFileAdapter` to
load this file format through the backend option `file`. The adapter is only a
snapshot JSON reader; the user-facing backend id names the analyzer. Because
NullAwayAnnotator is build-driven, this backend is registered only by the
Gradle runner and is not selectable from the XLint CLI.
A configured snapshot file that is missing, blank, unreadable, or not a regular
file fails fast with an `IllegalArgumentException`. Malformed JSON, unsupported
protocol versions, and invalid facts are warned about and ignored, leaving
unmatched declarations as `unknown`.

## Error handling

JSON-RPC errors are reserved for protocol and transport failures:

| Code | Meaning |
| --- | --- |
| `-32601` | Method not found |
| `-32602` | Invalid params (malformed request, unsupported property, unsupported subject) |
| `-32002` | Server not initialized |
| `-32800` | Request cancelled |
| `-32603` | Internal error |

An unresolved symbol or an element the backend cannot infer is not a JSON-RPC
error; it is returned as `unknown` (or omitted from a snapshot).

Invalid or unsupported `property` names should be rejected with `-32602`; a
server must not silently return `unknown` for a property it does not implement.

## XLint integration

XLint acts as the client. Rules must not depend on a particular backend.

The client-side model is a map from subject/element to `JavaNullability`:

```kotlin
interface NullabilityBackend {
    fun snapshot(): JavaNullabilityModel
    fun query(subject: Subject, element: Element): JavaNullability
}
```

Backends are selected by a user-facing analyzer id (for example `default`,
`source`, `jar-infer`, or the Gradle-only `nullaway`). Model adapters convert analyzer output
into a `NullabilitySnapshot`:

| Input | Adapter / backend | Notes |
| --- | --- | --- |
| In-process source analysis | `SourceNullabilityBackend` | Conservative source analysis; no build |
| RPC | `JarInferNullabilityBackend` | Connects to the JarInfer query service; uses `xlint/analysis/snapshot` |
| Snapshot file | `SnapshotFileAdapter` / `SnapshotFileFactSource` | Reads a snapshot JSON file produced by an offline tool |

Resolution order for a Java declaration:

1. explicit nullability annotations from the project sources or classpath
   (including annotations recognized by the Kotlin Analysis API);
2. a fact from the configured backend;
3. `unknown` -> preserve the existing platform-type behavior.

Rules such as `UncertainNullablePlatformTypeProcessor` query the model before
calling `hasFlexibleNullability` / `isFlexibleRecursive()`. A `nonNull` fact
suppresses platform-uncertainty smells for that element; a `nullable` fact uses
the nullable path; an `unknown` fact keeps the existing check.

## Versioning and extensibility

- The protocol version is carried in `initialize` and in snapshot results.
- New properties and element kinds are added by advertising them in the
  `analysisProvider` capability; a server must reject properties it does not
  implement.
- Future versions may add methods or fields; clients should ignore unknown
  fields, and servers should reject unsupported protocol versions during
  `initialize`.
- Source files and classpaths are treated as fixed for the lifetime of a
  session. If the project changes, the client should start a new session.
  Authentication and authorization are out of scope; the transport is assumed
  to be a trusted local process.
