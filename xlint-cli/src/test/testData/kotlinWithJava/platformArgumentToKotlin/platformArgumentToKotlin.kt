// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.PlatformArgumentToNonNullKotlinParameterProcessor

// FILE: JavaCaller.java
package platformArgumentToKotlin;

public class JavaCaller {
    public void call(String platformValue) {
        KotlinApi api = new KotlinApi();
        api.nonNull(platformValue); // EXPECT: 1
        api.nullable(platformValue);
        api.nonNull("known non-null");
    }
}
// FILE: KotlinApi.kt
package platformArgumentToKotlin

class KotlinApi {
    fun nonNull(value: String) {}
    fun nullable(value: String?) {}
}
// EXPECTATIONS:
// 1: PlatformArgumentPassedToNonNullKotlinParamIssue
//   affectedFiles:
//     - JavaCaller.java
//   anchor: {"language":"kotlin","owner":"platformArgumentToKotlin.KotlinApi","kind":"method","name":"nonNull","descriptor":"(String):Unit"}
//   anchorRole: parameter
//   content: platformValue
//   kotlinFunctionName: nonNull
//   parameterIndex: 0
//   startColumn: 21
