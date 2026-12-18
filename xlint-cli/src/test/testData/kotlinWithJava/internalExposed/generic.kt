// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.InternalExposedProcessor

// FILE: A.java
public class A extends B<KtInternal> implements IC<IKtInternal0> { // EXPECT: 1, 2
}

class B<T> {}

interface IC<T> {}
// FILE: KtInternal.kt
open internal class KtInternal

internal interface IKtInternal0
// EXPECTATIONS:
// 1: JavaExtendOrImplInternalKotlinIssue
//   affectedFiles:
//     - A.java
//     - KtInternal.kt
//   exposedTypes:
//     - IKtInternal0
//   javaClassFqName: A
//   startColumn: 49
// 2: JavaExtendOrImplInternalKotlinIssue
//   affectedFiles:
//     - A.java
//     - KtInternal.kt
//   exposedTypes:
//     - KtInternal
//   javaClassFqName: A
//   startColumn: 24
