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
fun local() {
    val value = A.func()
    value!! // EXPECT: 2
}
// EXPECTATIONS:
// 1: NonNullAssertionOnPlatformTypeIssue
//   affectedFiles:
//     - B.kt
//   anchor: {"language":"java","owner":"A","kind":"method","name":"func","descriptor":"()LA;"}
//   anchorRole: base
//   content: A.func()!!
//   startColumn: 13
// 2: NonNullAssertionOnPlatformTypeIssue
//   affectedFiles:
//     - B.kt
//   anchor: {"language":"java","owner":"A","kind":"method","name":"func","descriptor":"()LA;"}
//   anchorRole: base
//   content: value!!
//   startColumn: 5
