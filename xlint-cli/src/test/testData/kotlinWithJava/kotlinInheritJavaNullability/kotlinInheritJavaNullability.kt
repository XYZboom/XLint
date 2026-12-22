// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyProcessor

// FILE: java/JavaBase.java
package inherit.java;

public class JavaBase {
    public void platformParam(String value) {}

    public void platformParam2(String value) {}

    public String platformReturn() {
        return "";
    }

    public String platformBoth(String first, String second) {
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

    override fun platformBoth(
        first: String, // EXPECT: 3
        second: String // EXPECT: 4
    ): String = "" // EXPECT: 5
}
// EXPECTATIONS:
// 1: KotlinInheritJavaNullabilityInconsistencyIssue
//   affectedFiles:
//     - kotlin/Sub.kt
//   classFqName: inherit.kotlin.Sub
//   functionName: platformParam
//   parameterIndex: 0
//   returnTypeInconsistent: false
//   startColumn: 32
// 2: KotlinInheritJavaNullabilityInconsistencyIssue
//   affectedFiles:
//     - kotlin/Sub.kt
//   classFqName: inherit.kotlin.Sub
//   functionName: platformReturn
//   returnTypeInconsistent: true
//   startColumn: 36
// 3: KotlinInheritJavaNullabilityInconsistencyIssue
//   affectedFiles:
//     - kotlin/Sub.kt
//   anchor: {"language":"java","owner":"inherit.java.JavaBase","kind":"method","name":"platformBoth","descriptor":"(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"}
//   anchorRole: parameter
//   classFqName: inherit.kotlin.Sub
//   functionName: platformBoth
//   parameterIndex: 0
//   returnTypeInconsistent: false
//   startColumn: 9
// 4: KotlinInheritJavaNullabilityInconsistencyIssue
//   affectedFiles:
//     - kotlin/Sub.kt
//   anchor: {"language":"java","owner":"inherit.java.JavaBase","kind":"method","name":"platformBoth","descriptor":"(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"}
//   anchorRole: parameter
//   classFqName: inherit.kotlin.Sub
//   functionName: platformBoth
//   parameterIndex: 1
//   returnTypeInconsistent: false
//   startColumn: 9
// 5: KotlinInheritJavaNullabilityInconsistencyIssue
//   affectedFiles:
//     - kotlin/Sub.kt
//   anchor: {"language":"java","owner":"inherit.java.JavaBase","kind":"method","name":"platformBoth","descriptor":"(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"}
//   anchorRole: return
//   classFqName: inherit.kotlin.Sub
//   functionName: platformBoth
//   returnTypeInconsistent: true
//   startColumn: 8
