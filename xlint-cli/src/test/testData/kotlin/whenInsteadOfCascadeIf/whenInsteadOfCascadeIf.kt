// PROCESSOR: com.github.tnoalex.processor.kotlin.WhenInsteadOfCascadeIfProcessor

// FILE: WhenInsteadOfCascadeIf.kt
package whenInsteadOfCascadeIf

fun test(obj: Any) {
    if (obj is String){ // EXPECT: 1
        println("String")
    }else if(obj is Number){
        println("Number")
    }else if(obj is Boolean){
        println("Boolean")
    }else{
        println("Unknown")
    }
}
// EXPECTATIONS:
// 1: WhenInsteadOfCascadeIfIssue
//   affectedFiles:
//     - WhenInsteadOfCascadeIf.kt
//   cascadeDepth: 4
//   startColumn: 5
