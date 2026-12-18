// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.InternalExposedProcessor

// FILE: JavaReturn.java
public class JavaReturn {
    public KtInternal func() { // EXPECT: 1
        return new KtInternal();
    }
    public KtNotInternal func1() {
        return new KtNotInternal();
    }
}
// FILE: KtInternal.kt
internal class KtInternal
class KtNotInternal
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
