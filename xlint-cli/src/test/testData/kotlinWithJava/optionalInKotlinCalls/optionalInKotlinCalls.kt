// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.OptionalInKotlinProcessor

// FILE: JavaOptionalApi.java
package optionalCalls;

import java.util.Optional;

public class JavaOptionalApi {
    public static void accept(Optional<String> value) {}

    public static Optional<String> get() {
        return Optional.empty();
    }
}
// FILE: usage.kt
package optionalCalls

import java.util.Optional

fun createOptional() {
    println(Optional.of("x")) // EXPECT: 1
    println(Optional.empty<String>()) // EXPECT: 2
}

fun consumeJavaOptional(): String =
    JavaOptionalApi.get().orElse("fallback") // EXPECT: 3

fun passOptionalToJava() {
    JavaOptionalApi.accept(Optional.of("x"))
    JavaOptionalApi.accept(Optional.empty())
}
// EXPECTATIONS:
// 1: OptionalUsageIssue
//   affectedFiles:
//     - usage.kt
//   expression: "Optional.of(\"x\")"
//   startColumn: 13
// 2: OptionalUsageIssue
//   affectedFiles:
//     - usage.kt
//   expression: Optional.empty<String>()
//   startColumn: 13
// 3: OptionalUsageIssue
//   affectedFiles:
//     - usage.kt
//   expression: "JavaOptionalApi.get().orElse(\"fallback\")"
//   startColumn: 5
