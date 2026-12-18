// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.NonJVMStaticCompanionFunctionProcessor

// FILE: nonJVMStaticCompanionFunction.kt
package nonJVMStaticCompanionFunction

class Test {
    companion object {
        fun test(): String { // EXPECT: 1
            return "11"
        }

        @JvmStatic
        fun test1(): String {
            return "11"
        }
    }
}
// EXPECTATIONS:
// 1: NonJVMStaticCompanionFunctionIssue
//   affectedFiles:
//     - nonJVMStaticCompanionFunction.kt
//   functionSignature: nonJVMStaticCompanionFunction.Test.Companion.test()
//   startColumn: 9
