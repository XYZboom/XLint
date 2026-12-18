// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.OptionalInKotlinProcessor

// FILE: opt/Opt.kt
package opt

import java.util.Optional

class Opt {
    var name: Optional<String> = Optional.empty() // EXPECT: 1

    fun get(): Optional<String> = Optional.empty() // EXPECT: 2

    fun set(value: Optional<String>) {} // EXPECT: 3

    fun setTwo(
        first: Optional<String>, // EXPECT: 4
        second: Optional<String> // EXPECT: 5
    ) {}

    var wrapped: List<Optional<String>> = emptyList() // EXPECT: 6

    var plain: String = ""

    fun plainFun(value: String): String = value
}

class CtorOpt(
    val ctorName: Optional<String>, // EXPECT: 7
    val ctorWrapped: List<Optional<String>>, // EXPECT: 8
    val plainName: String
)
// EXPECTATIONS:
// 1: PropertyIsOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   propertyName: name
//   startColumn: 5
// 2: ReturnOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   classFqName: opt.Opt
//   functionName: get
//   startColumn: 5
// 3: ParameterOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   classFqName: opt.Opt
//   functionName: set
//   parameterIndices:
//     - 0
//   startColumn: 13
// 4: ParameterOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   classFqName: opt.Opt
//   functionName: setTwo
//   parameterIndices:
//     - 0
//   startColumn: 9
// 5: ParameterOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   classFqName: opt.Opt
//   functionName: setTwo
//   parameterIndices:
//     - 1
//   startColumn: 9
// 6: PropertyIsOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   propertyName: wrapped
//   startColumn: 5
// 7: PropertyIsOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   propertyName: ctorName
//   startColumn: 5
// 8: PropertyIsOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   propertyName: ctorWrapped
//   startColumn: 5
