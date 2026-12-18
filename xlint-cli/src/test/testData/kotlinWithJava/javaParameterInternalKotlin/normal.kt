// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.InternalExposedProcessor

// FILE: JavaClass.java
public class JavaClass {
    public void func(KtInternal ktInternal) { // EXPECT: 1
    }

    public void func1(KtNotInternal ktNotInternal) {
    }

    public void func2(KtNotInternal ktNotInternal, KtInternal ktInternal, int p, KtInternal2 ktInternal2) { // EXPECT: 2, 3
    }
}
// FILE: KtInternal.kt
internal class KtInternal
class KtNotInternal

internal class KtInternal2
// EXPECTATIONS:
// 1: JavaParameterInternalKotlinIssue
//   affectedFiles:
//     - JavaClass.java
//     - KtInternal.kt
//   javaClassFqName: JavaClass
//   javaMethodName: func
//   kotlinClassNames: [["KtInternal"]]
//   parameterIndices:
//     - 0
//   startColumn: 33
// 2: JavaParameterInternalKotlinIssue
//   affectedFiles:
//     - JavaClass.java
//     - KtInternal.kt
//   javaClassFqName: JavaClass
//   javaMethodName: func2
//   kotlinClassNames: [["KtInternal"]]
//   parameterIndices:
//     - 1
//   startColumn: 63
// 3: JavaParameterInternalKotlinIssue
//   affectedFiles:
//     - JavaClass.java
//     - KtInternal.kt
//   javaClassFqName: JavaClass
//   javaMethodName: func2
//   kotlinClassNames: [["KtInternal2"]]
//   parameterIndices:
//     - 3
//   startColumn: 94
