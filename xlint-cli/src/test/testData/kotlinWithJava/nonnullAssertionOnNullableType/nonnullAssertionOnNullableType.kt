// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor
// CONFIDENCE: EXTREMELY_LOW

// FILE: A.java
import org.jetbrains.annotations.Nullable;

public class A {
    @Nullable
    public static A func() {
        return null;
    }
}
// FILE: B.kt
fun main() {
    A.func()!! // EXPECT: 1
}
// EXPECTATIONS:
// 1: NonNullAssertionOnNullableTypeIssue
//   affectedFiles:
//     - B.kt
//   content: A.func()!!
//   startColumn: 5
