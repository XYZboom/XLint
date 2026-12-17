// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyProcessor

// FILE: java/JavaBase.java
package inherit.java;

public class JavaBase {
    public void platformParam(String value) {}

    public void platformParam2(String value) {}

    public String platformReturn() {
        return "";
    }
}
// FILE: kotlin/Sub.kt
package inherit.kotlin

import inherit.java.JavaBase

class Sub : JavaBase() {
    override fun platformParam(value: String) {} // EXPECT: 1

    override fun platformParam2(value: String?) {}

    override fun platformReturn(): String = "" // EXPECT: 2
}
// EXPECTATIONS:
// 1: KotlinInheritJavaNullabilityInconsistencyIssue
//   affectedFiles:
//     - kotlin/Sub.kt
//   classFqName: inherit.kotlin.Sub
//   functionName: platformParam
//   parameterIndices:
//     - 0
//   returnTypeInconsistent: false
// 2: KotlinInheritJavaNullabilityInconsistencyIssue
//   affectedFiles:
//     - kotlin/Sub.kt
//   classFqName: inherit.kotlin.Sub
//   functionName: platformReturn
//   parameterIndices: []
//   returnTypeInconsistent: true
