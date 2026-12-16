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

    /** // EXPECT-ANCHOR: callee_2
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
    A.func2(null) // EXPECT: 2
}
// EXPECTATIONS:
// 1: NullablePassedToPlatformParamIssue
//   affectedFiles:
//     - main.kt
//   calledFunctionFile: A.java
//   calledFunctionName: func1
//   calledFunctionStartLine: @callee_1
//   content: func1(a)
//   parameterIndex: 0
// 2: NullablePassedToPlatformParamIssue
//   affectedFiles:
//     - main.kt
//   calledFunctionFile: A.java
//   calledFunctionName: func2
//   calledFunctionStartLine: @callee_2
//   content: func2(null)
//   parameterIndex: 0
