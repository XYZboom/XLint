package com.github.tnoalex.issues

/**
 * The coarse review unit for a diagnostic: the declaration whose contract
 * triggered the report.
 *
 * A method declaration is one anchor regardless of whether the issue concerns
 * one of its parameters or its return value. Parameter index and
 * return-vs-parameter direction stay on the issue as detail fields.
 *
 * [descriptor] distinguishes overloads (JVM descriptor for Java declarations;
 * a stable parameter-type signature for Kotlin declarations when available).
 */
data class IssueAnchor(
    val language: String,
    val owner: String,
    val kind: IssueAnchorKind,
    val name: String,
    val descriptor: String? = null,
) {
    val stableKey: String
        get() = listOf(language, owner, kind.wireName, name, descriptor ?: "").joinToString("|")

    fun toReportMap(): LinkedHashMap<String, Any> {
        val map = LinkedHashMap<String, Any>()
        map["language"] = language
        map["owner"] = owner
        map["kind"] = kind.wireName
        map["name"] = name
        descriptor?.let { map["descriptor"] = it }
        return map
    }
}

enum class IssueAnchorKind(val wireName: String) {
    METHOD("method"),
    CONSTRUCTOR("constructor"),
    FIELD("field"),
    PROPERTY("property"),
    TYPE("type"),
    UNKNOWN("unknown");

    companion object {
        fun fromWireName(value: String): IssueAnchorKind =
            entries.firstOrNull { it.wireName == value.lowercase() } ?: UNKNOWN
    }
}
