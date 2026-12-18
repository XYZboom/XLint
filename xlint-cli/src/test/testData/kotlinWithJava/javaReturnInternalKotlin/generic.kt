// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.InternalExposedProcessor

// FILE: JavaReturn.java
public class JavaReturn {
    public KtGeneric<KtInternal> func() { // EXPECT: 1
        return null;
    }
    public KtNotInternal func1() {
        return null;
    }
}
// FILE: KtInternal.kt
internal class KtInternal
class KtNotInternal

class KtGeneric<T>
// EXPECTATIONS:
// 1: JavaReturnInternalKotlinIssue
//   affectedFiles:
//     - JavaReturn.java
//     - KtInternal.kt
//   javaClassFqName: JavaReturn
//   javaMethodName: func
//   kotlinClassFqNames:
//     - KtInternal
//   startColumn: 12
