// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.InternalExposedProcessor

// FILE: JavaClass.java
public class JavaClass {
    public void func(KtGeneric<KtInternal> ktInternal) { // EXPECT: 1
    }

    public void func1(KtNotInternal ktNotInternal) {
    }

    public void func2(KtNotInternal ktNotInternal, KtGeneric<KtInternal> ktInternal, // EXPECT: 2
                      int p, KtGeneric<KtInternal2> ktInternal2) {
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
// 2: JavaParameterInternalKotlinIssue
//   affectedFiles:
//     - JavaClass.java
//     - KtInternal.kt
//   javaClassFqName: JavaClass
//   javaMethodName: func2
//   kotlinClassNames: [["KtInternal"],["KtInternal2"]]
//   parameterIndices:
//     - 1
//     - 3
