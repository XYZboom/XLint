// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.NonJVMFieldCompanionValueProcessor

// FILE: nonJvmFieldCompanionValue.kt
package nonJvmFieldCompanionValue

class Test {
    companion object {
        const val str = "12323"
        val strts = "2222" // EXPECT: 1

        @JvmField
        val ste = "ste"

        val tt by lazy { "" }
    }
}
// EXPECTATIONS:
// 1: NonJVMFieldCompanionValueIssue
//   affectedFiles:
//     - nonJvmFieldCompanionValue.kt
//   content: "val strts = \"2222\""
//   propertyName: nonJvmFieldCompanionValue.Test.Companion.strts
//   startColumn: 9
