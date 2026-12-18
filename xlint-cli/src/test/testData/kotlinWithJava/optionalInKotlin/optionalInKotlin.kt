// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.OptionalInKotlinProcessor

// FILE: opt/Opt.kt
package opt

import java.util.Optional

class Opt {
    var name: Optional<String> = Optional.empty() // EXPECT: 1

    fun get(): Optional<String> = Optional.empty() // EXPECT: 2

    fun set(value: Optional<String>) {} // EXPECT: 3

    var wrapped: List<Optional<String>> = emptyList() // EXPECT: 4

    var plain: String = ""

    fun plainFun(value: String): String = value
}

class CtorOpt(
    val ctorName: Optional<String>, // EXPECT: 5
    val ctorWrapped: List<Optional<String>>, // EXPECT: 6
    val plainName: String
)
// EXPECTATIONS:
// 1: PropertyIsOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   propertyName: name
// 2: ReturnOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   classFqName: opt.Opt
//   functionName: get
// 3: ParameterOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   classFqName: opt.Opt
//   functionName: set
//   parameterIndices:
//     - 0
// 4: PropertyIsOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   propertyName: wrapped
// 5: PropertyIsOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   propertyName: ctorName
// 6: PropertyIsOptionalIssue
//   affectedFiles:
//     - opt/Opt.kt
//   propertyName: ctorWrapped
