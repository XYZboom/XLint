package io.github.xyzboom.xlint.analysis

import org.eclipse.lsp4j.jsonrpc.services.JsonNotification
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import java.util.concurrent.CompletableFuture

const val XAP_PROTOCOL_VERSION = "0.1"

/**
 * XLint Analysis Protocol (XAP) wire types and JSON-RPC service interfaces.
 *
 * The protocol follows `doc/analysis_protocol.md`: JSON-RPC 2.0 over LSP-style
 * `Content-Length` framed streams, with initialize/initialized/shutdown/exit
 * lifecycle and `xlint/analysis/snapshot` / `xlint/analysis/query` methods.
 */
interface XapServer {
    @JsonRequest("initialize")
    fun initialize(params: XapInitializeParams): CompletableFuture<XapInitializeResult>

    @JsonNotification("initialized")
    fun initialized()

    @JsonRequest("shutdown")
    fun shutdown(): CompletableFuture<Any?>

    @JsonNotification("exit")
    fun exit()

    @JsonRequest("xlint/analysis/snapshot")
    fun snapshot(params: XapSnapshotParams): CompletableFuture<XapSnapshotResult>

    @JsonRequest("xlint/analysis/query")
    fun query(params: XapQueryParams): CompletableFuture<XapQueryResult>
}

/**
 * The service does not currently send client-facing notifications, but LSP4J
 * requires a remote interface for the server side.
 */
interface XapClient

data class XapInitializeParams(
    val protocolVersion: String? = null,
    val processId: Int? = null,
    val rootUri: String? = null,
    val capabilities: Map<String, Any?>? = null,
    val initializationOptions: XapInitializationOptions? = null,
)

data class XapInitializationOptions(
    val language: String? = null,
    val sourceRoots: List<String>? = null,
    val classpath: List<String>? = null,
    val jdkHome: String? = null,
    val languageLevel: Int? = null,
)

data class XapInitializeResult(
    val protocolVersion: String = XAP_PROTOCOL_VERSION,
    val capabilities: XapServerCapabilities,
    val serverInfo: XapServerInfo,
)

data class XapServerCapabilities(
    val analysisProvider: XapAnalysisProviderCapabilities,
)

data class XapAnalysisProviderCapabilities(
    val properties: List<String>,
    val elements: List<String>,
    val languages: List<String>,
    val supportsSnapshot: Boolean,
    val supportsQuery: Boolean,
    val requiresBuild: Boolean,
)

data class XapServerInfo(
    val name: String,
    val version: String,
)

data class XapSnapshotParams(
    val properties: List<String>,
)

data class XapSnapshotResult(
    val protocolVersion: String = XAP_PROTOCOL_VERSION,
    val facts: List<XapFact>,
)

data class XapQueryParams(
    val subject: XapSubject,
    val element: XapElement,
    val property: String = NULLABILITY_PROPERTY,
)

data class XapQueryResult(
    val value: String,
)

data class XapSubject(
    val language: String,
    val kind: String,
    val owner: String? = null,
    val name: String? = null,
    val descriptor: String? = null,
    val uri: String? = null,
    val position: XapPosition? = null,
)

data class XapPosition(
    val line: Int,
    val character: Int,
)

data class XapElement(
    val kind: String,
    val index: Int? = null,
)

data class XapFact(
    val subject: XapSubject,
    val element: XapElement,
    val property: String = NULLABILITY_PROPERTY,
    val value: String,
)

internal fun XapFact.toNullabilityFact(): NullabilityFact? {
    if (property != NULLABILITY_PROPERTY || subject.language != "java") return null
    val value = when (value) {
        "nullable" -> JavaNullability.NULLABLE
        "nonNull" -> JavaNullability.NONNULL
        "unknown" -> JavaNullability.UNKNOWN
        else -> return null
    }
    val subject = when (subject.kind) {
        "method" -> Subject.JavaMethod(
            owner = subject.owner ?: return null,
            name = subject.name ?: return null,
            descriptor = subject.descriptor ?: return null,
        )

        "field" -> Subject.JavaField(
            owner = subject.owner ?: return null,
            name = subject.name ?: return null,
            descriptor = subject.descriptor ?: return null,
        )

        else -> return null
    }
    val element = when (element.kind) {
        "return" -> Element.Return
        "parameter" -> Element.Parameter(element.index ?: return null)
        "field" -> Element.Field
        else -> return null
    }
    if (subject is Subject.JavaField && element != Element.Field) return null
    if (subject is Subject.JavaMethod && element == Element.Field) return null
    return NullabilityFact(subject, element, value = value)
}
