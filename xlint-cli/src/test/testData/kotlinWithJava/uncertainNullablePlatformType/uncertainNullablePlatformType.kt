// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor

// FILE: java/JavaLibSample0.java
package unclearPlatformType.java;

import unclearPlatformType.kotlin.InterfaceA;
import unclearPlatformType.kotlin.InterfaceB;

import java.util.Random;

public class JavaLibSample0 {
    public static String funcInJava0() {
        Random random = new Random();
        if (random.nextInt() > 10) {
            return "11111";
        } else {
            return null;
        }
    }

    public static JavaMd funcInJava1() {
        Random random = new Random();
        if (random.nextInt() > 10) {
            return null;
        }
        return new JavaMd();
    }

    public static InterfaceA intAInJava(){
        return  new AInJava();
    }

    public static InterfaceB intBInJava(){
        return new BInJava();
    }
}

class AInJava implements InterfaceA, InterfaceB{

}

class BInJava implements InterfaceA,InterfaceB{

}
// FILE: java/JavaMd.java
package unclearPlatformType.java;

public class JavaMd {
    public int prop;

    public String name(){
        return "";
    }
}
// FILE: kotlin/unclearPlatformType/kotlin/KotlinInvokerSample0.kt
package unclearPlatformType.kotlin

import unclearPlatformType.java.JavaLibSample0

fun funcInKotlin0(param:Int) {
//    val data: dynamic = "112"
    val union = if(param > 1) JavaLibSample0.intAInJava() else JavaLibSample0.intBInJava()
    val value = JavaLibSample0.funcInJava0()
    println(value)
}

interface InterfaceA {

}

interface InterfaceB {

}

class UseA : InterfaceA, InterfaceB {

}

class UseB : InterfaceA, InterfaceB {

}
// FILE: kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
package unclearPlatformType.kotlin

import unclearPlatformType.java.JavaLibSample0

val x = JavaLibSample0.funcInJava0() // EXPECT: 1
val y: String
    get() = JavaLibSample0.funcInJava1.name() // EXPECT: 2, 3
class KotlinMemberSample {
    private val property0 = JavaLibSample0.funcInJava0() // EXPECT: 4
    private val property1 // EXPECT: 5
        get() = JavaLibSample0.funcInJava0()

    fun test1(str: String) {

    }

    fun test() {
        val x = JavaLibSample0.funcInJava0() // EXPECT: 6
        test1(x) // EXPECT: 11
        if (x != null) {
            test1(x)
            test1(JavaLibSample0.funcInJava0()) // EXPECT: 7
            test1(JavaLibSample0.funcInJava0()!!) // EXPECT: 8
        } else {
            test1(x)
            println("x is null")
        }
        test1(x) // EXPECT: 12
    }

    fun inKotlin(){
        val x = JavaLibSample0.funcInJava1.name() // EXPECT: 9, 10
        test1(x) // EXPECT: 13
    }
}
// EXPECTATIONS:
// 1: UncertainNullablePlatformTypeInPropertyIssue
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"java","owner":"unclearPlatformType.java.JavaLibSample0","kind":"method","name":"funcInJava0","descriptor":"()Ljava/lang/String;"}
//   anchorRole: property
//   content: val x = JavaLibSample0.funcInJava0()
//   lowerBound: kotlin/String
//   propertyName: x
//   startColumn: 1
//   upperBound: kotlin/String?
// 2: UncertainNullablePlatformCallerIssue
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"java","owner":"unclearPlatformType.java.JavaLibSample0","kind":"method","name":"funcInJava1","descriptor":"()LunclearPlatformType/java/JavaMd;"}
//   anchorRole: receiver
//   caller: JavaLibSample0.funcInJava1
//   content: JavaLibSample0.funcInJava1
//   smartCastedActualType: no smart cast
//   startColumn: 13
// 3: UncertainNullablePlatformExpressionUsageIssue
//   actualType: kotlin/String!
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"java","owner":"unclearPlatformType.java.JavaMd","kind":"method","name":"name","descriptor":"()Ljava/lang/String;"}
//   anchorRole: return
//   content: JavaLibSample0.funcInJava1.name()
//   expectType: kotlin/String
//   smartCastedActualType: no smart cast
//   startColumn: 13
// 4: UncertainNullablePlatformTypeInPropertyIssue
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"java","owner":"unclearPlatformType.java.JavaLibSample0","kind":"method","name":"funcInJava0","descriptor":"()Ljava/lang/String;"}
//   anchorRole: property
//   content: private val property0 = JavaLibSample0.funcInJava0()
//   lowerBound: kotlin/String
//   propertyName: property0
//   startColumn: 5
//   upperBound: kotlin/String?
// 5: UncertainNullablePlatformTypeInPropertyIssue
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"java","owner":"unclearPlatformType.java.JavaLibSample0","kind":"method","name":"funcInJava0","descriptor":"()Ljava/lang/String;"}
//   anchorRole: property
//   lowerBound: kotlin/String
//   propertyName: property1
//   startColumn: 5
//   upperBound: kotlin/String?
// 6: UncertainNullablePlatformTypeInPropertyIssue
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"java","owner":"unclearPlatformType.java.JavaLibSample0","kind":"method","name":"funcInJava0","descriptor":"()Ljava/lang/String;"}
//   anchorRole: property
//   content: val x = JavaLibSample0.funcInJava0()
//   lowerBound: kotlin/String
//   propertyName: x
//   startColumn: 9
//   upperBound: kotlin/String?
// 7: UncertainNullablePlatformExpressionUsageIssue
//   actualType: kotlin/String!
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"java","owner":"unclearPlatformType.java.JavaLibSample0","kind":"method","name":"funcInJava0","descriptor":"()Ljava/lang/String;"}
//   anchorRole: return
//   content: JavaLibSample0.funcInJava0()
//   expectType: kotlin/String
//   smartCastedActualType: no smart cast
//   startColumn: 19
// 8: NonNullAssertionOnPlatformTypeIssue
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"java","owner":"unclearPlatformType.java.JavaLibSample0","kind":"method","name":"funcInJava0","descriptor":"()Ljava/lang/String;"}
//   anchorRole: base
//   content: JavaLibSample0.funcInJava0()!!
//   startColumn: 19
// 9: UncertainNullablePlatformCallerIssue
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"java","owner":"unclearPlatformType.java.JavaLibSample0","kind":"method","name":"funcInJava1","descriptor":"()LunclearPlatformType/java/JavaMd;"}
//   anchorRole: receiver
//   caller: JavaLibSample0.funcInJava1
//   content: JavaLibSample0.funcInJava1
//   smartCastedActualType: no smart cast
//   startColumn: 17
// 10: UncertainNullablePlatformTypeInPropertyIssue
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"java","owner":"unclearPlatformType.java.JavaMd","kind":"method","name":"name","descriptor":"()Ljava/lang/String;"}
//   anchorRole: property
//   content: val x = JavaLibSample0.funcInJava1.name()
//   lowerBound: kotlin/String
//   propertyName: x
//   startColumn: 9
//   upperBound: kotlin/String?
// 11: UncertainNullablePlatformExpressionUsageIssue
//   actualType: kotlin/String!
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"kotlin","owner":"unclearPlatformType.kotlin.KotlinMemberSample.test","kind":"property","name":"x"}
//   anchorRole: return
//   content: x
//   expectType: kotlin/String
//   smartCastedActualType: no smart cast
//   startColumn: 15
// 12: UncertainNullablePlatformExpressionUsageIssue
//   actualType: kotlin/String!
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"kotlin","owner":"unclearPlatformType.kotlin.KotlinMemberSample.test","kind":"property","name":"x"}
//   anchorRole: return
//   content: x
//   expectType: kotlin/String
//   smartCastedActualType: no smart cast
//   startColumn: 15
// 13: UncertainNullablePlatformExpressionUsageIssue
//   actualType: kotlin/String!
//   affectedFiles:
//     - kotlin/unclearPlatformType/kotlin/KotlinMemberSample.kt
//   anchor: {"language":"kotlin","owner":"unclearPlatformType.kotlin.KotlinMemberSample.inKotlin","kind":"property","name":"x"}
//   anchorRole: return
//   content: x
//   expectType: kotlin/String
//   smartCastedActualType: no smart cast
//   startColumn: 15
