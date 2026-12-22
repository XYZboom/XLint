// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor

// FILE: GetterBean.java
package javaGetterPlatformUsage;

public class GetterBean {
    public String getText() { return null; } // Fixture: unannotated getter deliberately returns null for positive use-site cases.
    @org.jetbrains.annotations.NotNull
    public String getNonNullText() { return "text"; } // Fixture: non-null contract for a negative case.
    public int getCount() { return 1; } // Fixture: primitive getter for a negative case.
}
// FILE: usage.kt
package javaGetterPlatformUsage

import java.net.URI

private fun consume(value: String) {}

class UrlState(uri: URI) {
    var scheme: String = ""
    init {
        scheme = uri.scheme // Positive (smell): Java getter result assigned to non-null String; expect expression-usage warning. // EXPECT: 1
    }
}

fun getterInitializer(bean: GetterBean) {
    val text: String = bean.text // Positive (smell): Java getter result initializes non-null String; expect expression-usage warning. // EXPECT: 2
}

fun getterArgument(bean: GetterBean) {
    consume(bean.text) // Positive (smell): Java getter result passed to non-null parameter; expect expression-usage warning. // EXPECT: 3
}

fun getterReturn(bean: GetterBean): String = bean.text // Positive (smell): Java getter result returned as non-null String; expect expression-usage warning. // EXPECT: 4

fun explicitGetter(uri: URI): String = uri.getScheme() // Positive control (smell): explicit Java getter call; existing expression-usage warning must remain. // EXPECT: 5

fun safeUses(bean: GetterBean, uri: URI) {
    val nullable: String? = bean.text // Negative: nullable target permits null; no expression-usage warning.
    val inferred = bean.text // Negative for expression usage: inferred platform type has no non-null target.
    val fallback: String = bean.text ?: "" // Negative: Elvis supplies a non-null fallback.
    val scheme = uri.scheme // Negative for expression usage: inferred platform type accepts null here.
    if (scheme != null) consume(scheme) // Negative: this same local value is proven non-null.
    uri.scheme?.let { consume(it) } // Negative: safe call skips null and the lambda receives a non-null value.
    val kotlinProperty = "non-null".length // Negative: ordinary non-null Kotlin property, not a Java platform result.
    val parenthesizedFallback: String = ((bean.text)) ?: "" // Negative: parentheses do not remove the Elvis null handling.
    val definitelyNonNull: String = bean.nonNullText // Negative: Java getter has an explicit @NotNull contract.
    val primitive: Int = bean.count // Negative: Java primitive result cannot be null.
}
// EXPECTATIONS:
// 1: UncertainNullablePlatformExpressionUsageIssue
//   actualType: kotlin/String!
//   affectedFiles:
//     - usage.kt
//   anchor: {"language":"java","owner":"java.net.URI","kind":"method","name":"getScheme","descriptor":"()Ljava/lang/String;"}
//   anchorRole: return
//   content: uri.scheme
//   expectType: kotlin/String
//   smartCastedActualType: no smart cast
//   startColumn: 18
// 2: UncertainNullablePlatformExpressionUsageIssue
//   actualType: kotlin/String!
//   affectedFiles:
//     - usage.kt
//   anchor: {"language":"java","owner":"javaGetterPlatformUsage.GetterBean","kind":"method","name":"getText","descriptor":"()Ljava/lang/String;"}
//   anchorRole: return
//   content: bean.text
//   expectType: kotlin/String
//   smartCastedActualType: no smart cast
//   startColumn: 24
// 3: UncertainNullablePlatformExpressionUsageIssue
//   actualType: kotlin/String!
//   affectedFiles:
//     - usage.kt
//   anchor: {"language":"java","owner":"javaGetterPlatformUsage.GetterBean","kind":"method","name":"getText","descriptor":"()Ljava/lang/String;"}
//   anchorRole: return
//   content: bean.text
//   expectType: kotlin/String
//   smartCastedActualType: no smart cast
//   startColumn: 13
// 4: UncertainNullablePlatformExpressionUsageIssue
//   actualType: kotlin/String!
//   affectedFiles:
//     - usage.kt
//   anchor: {"language":"java","owner":"javaGetterPlatformUsage.GetterBean","kind":"method","name":"getText","descriptor":"()Ljava/lang/String;"}
//   anchorRole: return
//   content: bean.text
//   expectType: kotlin/String
//   smartCastedActualType: no smart cast
//   startColumn: 46
// 5: UncertainNullablePlatformExpressionUsageIssue
//   actualType: kotlin/String!
//   affectedFiles:
//     - usage.kt
//   anchor: {"language":"java","owner":"java.net.URI","kind":"method","name":"getScheme","descriptor":"()Ljava/lang/String;"}
//   anchorRole: return
//   content: uri.getScheme()
//   expectType: kotlin/String
//   smartCastedActualType: no smart cast
//   startColumn: 40
