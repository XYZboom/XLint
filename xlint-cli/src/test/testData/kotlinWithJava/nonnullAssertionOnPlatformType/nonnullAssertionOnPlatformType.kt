// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor

// FILE: A.java
public class A {
    public static A func() {
        return null;
    }
}
// FILE: B.kt
fun main() {
    val a = A.func()!! // EXPECT: 1
}
// EXPECTATIONS:
// 1: NonNullAssertionOnPlatformTypeIssue
//   affectedFiles:
//     - B.kt
//   content: A.func()!!
//   startColumn: 13
