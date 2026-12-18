// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.InternalExposedProcessor

// FILE: JavaClass.java
public class JavaClass {
    public void func(KtGeneric<KtInternal> ktInternal) { // EXPECT: 1
    }

    public void func1(KtNotInternal ktNotInternal) {
    }

    public void func2(KtNotInternal ktNotInternal, KtGeneric<KtInternal> ktInternal, // EXPECT: 2
                      int p, KtGeneric<KtInternal2> ktInternal2) { // EXPECT: 3
    }
}
// FILE: KtInternal.kt
internal class KtInternal
class KtNotInternal

internal class KtInternal2

class KtGeneric<T>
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
//   startColumn: 44
// 2: JavaParameterInternalKotlinIssue
//   affectedFiles:
//     - JavaClass.java
//     - KtInternal.kt
//   javaClassFqName: JavaClass
//   javaMethodName: func2
//   kotlinClassNames: [["KtInternal"]]
//   parameterIndices:
//     - 1
//   startColumn: 74
// 3: JavaParameterInternalKotlinIssue
//   affectedFiles:
//     - JavaClass.java
//     - KtInternal.kt
//   javaClassFqName: JavaClass
//   javaMethodName: func2
//   kotlinClassNames: [["KtInternal2"]]
//   parameterIndices:
//     - 3
//   startColumn: 53
