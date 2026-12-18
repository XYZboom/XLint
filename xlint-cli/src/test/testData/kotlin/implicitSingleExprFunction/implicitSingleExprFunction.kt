// PROCESSOR: com.github.tnoalex.processor.kotlin.ImplicitSingleExprFunctionProcessor

// FILE: ImplicitSingleExprFunctionSample0.kt
package implicitSingleExprFunction

val array = ArrayList<Int>()

fun test(str: String) = JavaVoidReturn.inJava()
fun test0() = java.lang.String.valueOf(1) // EXPECT: 1
fun test1(): String = java.lang.String.valueOf(1)

fun test2(): String {
    return "123123"
}
// FILE: JavaVoidReturn.java
package implicitSingleExprFunction;

public class JavaVoidReturn {
    public static  void inJava(){
        System.out.println("223");
    }
}
// EXPECTATIONS:
// 1: ImplicitSingleExprFunctionIssue
//   affectedFiles:
//     - ImplicitSingleExprFunctionSample0.kt
//   content: fun test0() = java.lang.String.valueOf(1)
//   functionSignature: implicitSingleExprFunction.test0()
//   startColumn: 1
