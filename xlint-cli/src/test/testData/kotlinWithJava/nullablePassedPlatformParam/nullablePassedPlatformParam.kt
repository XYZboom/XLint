// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor
// CONFIDENCE: LOW

// FILE: A.java
import org.jetbrains.annotations.Nullable;

public class A {
    public int a = 1;
    public static void func(@Nullable A a) {
        System.out.println(a.a);
    }

    public static void func1(A a) { // EXPECT-ANCHOR: callee_1
        System.out.println(a.a);
    }

    public static void func3(A first, A second) { // EXPECT-ANCHOR: callee_2 // EXPECT-ANCHOR: callee_3
        System.out.println(first.a + second.a);
    }

    public static void func4(A first) { // EXPECT-ANCHOR: callee_5
        System.out.println(first.a);
    }

    public static void func4(A first, A second) { // EXPECT-ANCHOR: callee_6 // EXPECT-ANCHOR: callee_7
        System.out.println(first.a + second.a);
    }

    /** // EXPECT-ANCHOR: callee_4
     * in Kotlin K2 the type T is specified as a platform type.
     */
    public static <T> T func2(T t) {
        return null;
    }
}
// FILE: main.kt
fun main() {
    val a: A? = A()
    A.func(a)
    A.func1(a) // EXPECT: 1
    A.func3(a, null) // EXPECT: 2, 3
    A.func2(null) // EXPECT: 4
    A.func4(a) // EXPECT: 5
    A.func4(a, null) // EXPECT: 6, 7
}
// EXPECTATIONS:
// 1: NullablePassedToPlatformParamIssue
//   affectedFiles:
//     - main.kt
//   anchor: {"language":"java","owner":"A","kind":"method","name":"func1","descriptor":"(LA;)V"}
//   anchorRole: parameter
//   calledFunctionFile: A.java
//   calledFunctionName: func1
//   calledFunctionStartLine: @callee_1
//   content: func1(a)
//   parameterIndex: 0
//   startColumn: 13
// 2: NullablePassedToPlatformParamIssue
//   affectedFiles:
//     - main.kt
//   anchor: {"language":"java","owner":"A","kind":"method","name":"func3","descriptor":"(LA;LA;)V"}
//   anchorRole: parameter
//   calledFunctionFile: A.java
//   calledFunctionName: func3
//   calledFunctionStartLine: @callee_2
//   content: func3(a, null)
//   parameterIndex: 0
//   startColumn: 13
// 3: NullablePassedToPlatformParamIssue
//   affectedFiles:
//     - main.kt
//   anchor: {"language":"java","owner":"A","kind":"method","name":"func3","descriptor":"(LA;LA;)V"}
//   anchorRole: parameter
//   calledFunctionFile: A.java
//   calledFunctionName: func3
//   calledFunctionStartLine: @callee_3
//   content: func3(a, null)
//   parameterIndex: 1
//   startColumn: 16
// 4: NullablePassedToPlatformParamIssue
//   affectedFiles:
//     - main.kt
//   anchor: {"language":"java","owner":"A","kind":"method","name":"func2","descriptor":"(Ljava/lang/Object;)Ljava/lang/Object;"}
//   anchorRole: parameter
//   calledFunctionFile: A.java
//   calledFunctionName: func2
//   calledFunctionStartLine: @callee_4
//   content: func2(null)
//   parameterIndex: 0
//   startColumn: 13
// 5: NullablePassedToPlatformParamIssue
//   affectedFiles:
//     - main.kt
//   anchor: {"language":"java","owner":"A","kind":"method","name":"func4","descriptor":"(LA;)V"}
//   anchorRole: parameter
//   calledFunctionFile: A.java
//   calledFunctionName: func4
//   calledFunctionStartLine: @callee_5
//   content: func4(a)
//   parameterIndex: 0
//   startColumn: 13
// 6: NullablePassedToPlatformParamIssue
//   affectedFiles:
//     - main.kt
//   anchor: {"language":"java","owner":"A","kind":"method","name":"func4","descriptor":"(LA;LA;)V"}
//   anchorRole: parameter
//   calledFunctionFile: A.java
//   calledFunctionName: func4
//   calledFunctionStartLine: @callee_6
//   content: func4(a, null)
//   parameterIndex: 0
//   startColumn: 13
// 7: NullablePassedToPlatformParamIssue
//   affectedFiles:
//     - main.kt
//   anchor: {"language":"java","owner":"A","kind":"method","name":"func4","descriptor":"(LA;LA;)V"}
//   anchorRole: parameter
//   calledFunctionFile: A.java
//   calledFunctionName: func4
//   calledFunctionStartLine: @callee_7
//   content: func4(a, null)
//   parameterIndex: 1
//   startColumn: 16
