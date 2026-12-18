// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.InternalExposedProcessor

// FILE: java/UseInternalInJava0.java
package internaltest.java;

import internaltest.kotlin.InternalInterfaceInKotlin;
import internaltest.kotlin.InternalOpenClassInKotlin;

public class UseInternalInJava0 extends InternalOpenClassInKotlin{ // EXPECT: 1

     class UseInternalInterfaceInJava implements InternalInterfaceInKotlin{

        public class InJavaUseInternal extends InternalOpenClassInKotlin{

        }
    }
}
// FILE: java/UseInternalInJava1.java
package internaltest.java;


import internaltest.kotlin.InternalAbstractClassInKotlin;
import internaltest.kotlin.InternalInterfaceInKotlin;

public class UseInternalInJava1 extends InternalAbstractClassInKotlin implements InternalInterfaceInKotlin{ // EXPECT: 2, 3

}
// FILE: java/UseInternalInJava2.java
package internaltest.java;

import internaltest.kotlin.InternalInterfaceInKotlin;

public interface UseInternalInJava2 extends InternalInterfaceInKotlin { // EXPECT: 4

}
// FILE: kotlin/InternalAbstractClassInKotlin.kt
package internaltest.kotlin

internal abstract class InternalAbstractClassInKotlin {
}
// FILE: kotlin/InternalInterfaceInKotlin.kt
package internaltest.kotlin
internal interface InternalInterfaceInKotlin {
}
// FILE: kotlin/InternalOpenClassInKotlin.kt
package internaltest.kotlin

internal open class InternalOpenClassInKotlin {
}
// EXPECTATIONS:
// 1: JavaExtendOrImplInternalKotlinIssue
//   affectedFiles:
//     - java/UseInternalInJava0.java
//     - kotlin/InternalOpenClassInKotlin.kt
//   exposedTypes:
//     - internaltest.kotlin.InternalOpenClassInKotlin
//   javaClassFqName: internaltest.java.UseInternalInJava0
//   startColumn: 41
// 2: JavaExtendOrImplInternalKotlinIssue
//   affectedFiles:
//     - java/UseInternalInJava1.java
//     - kotlin/InternalAbstractClassInKotlin.kt
//   exposedTypes:
//     - internaltest.kotlin.InternalAbstractClassInKotlin
//   javaClassFqName: internaltest.java.UseInternalInJava1
//   startColumn: 41
// 3: JavaExtendOrImplInternalKotlinIssue
//   affectedFiles:
//     - java/UseInternalInJava1.java
//     - kotlin/InternalInterfaceInKotlin.kt
//   exposedTypes:
//     - internaltest.kotlin.InternalInterfaceInKotlin
//   javaClassFqName: internaltest.java.UseInternalInJava1
//   startColumn: 82
// 4: JavaExtendOrImplInternalKotlinIssue
//   affectedFiles:
//     - java/UseInternalInJava2.java
//     - kotlin/InternalInterfaceInKotlin.kt
//   exposedTypes:
//     - internaltest.kotlin.InternalInterfaceInKotlin
//   javaClassFqName: internaltest.java.UseInternalInJava2
//   startColumn: 45
