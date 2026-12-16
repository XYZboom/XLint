// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.IncomprehensibleJavaFacadeNameProcessor

// FILE: Correct.kt
@file:JvmName("Name")

package incomprehensibleJavaFacadeName

val testProperty: String = "111"

fun test() {

}
// FILE: IncomprehensibleClassName.kt
//@file:JvmName("Name") // EXPECT-FILE: 1

package incomprehensibleJavaFacadeName

val testProperty: String = "111"

fun test() {

}
// EXPECTATIONS:
// 1: IncomprehensibleJavaFacadeNameIssue
//   affectedFiles:
//     - IncomprehensibleClassName.kt
//   hasTopLevelFunction: true
//   hasTopLevelProperty: true
//   javaFacadeName: IncomprehensibleClassNameKt
