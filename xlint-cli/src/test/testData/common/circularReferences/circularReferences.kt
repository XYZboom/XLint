// PROCESSOR: com.github.tnoalex.processor.common.CircularReferencesProcessor

// FILE: pkg0/CircularReferences0.kt
package circularceferences.pkg0 // EXPECT-FILE: 1

class CircularReferences0 {

    fun funC0(){
        val c1 = CircularReferences1()
        c1.funcC1()
        println("C0 fun")
    }
}
// FILE: pkg0/CircularReferences1.kt
package circularceferences.pkg0

class CircularReferences1 {
    val c0 = CircularReferences0()
    fun funcC1(){
        println("C1 func")
        c0.funC0()
    }
}
// FILE: pkg1/CircularReferences0.kt
package circularceferences.pkg1 // EXPECT-FILE: 2

abstract class CircularReferences0 {
    fun func0() {
        val c2 = CircularReferences2()
        c2.func2()
    }
}
// FILE: pkg1/CircularReferences1.kt
package circularceferences.pkg1

class CircularReferences1 : CircularReferences0() {
    fun funC1(){
        println("Func in C1")
    }
}
// FILE: pkg1/CircularReferences2.kt
package circularceferences.pkg1


class CircularReferences2 {
    val c1 = CircularReferences1()
     fun func2(){
         println("func in c2")
     }
}
// EXPECTATIONS:
// 1: CircularReferencesIssue
//   affectedFiles:
//     - pkg0/CircularReferences0.kt
//     - pkg0/CircularReferences1.kt
//   refMatrix: {"matrix":[[0,1],[1,0]],"nodes":["pkg0/CircularReferences0.kt","pkg0/CircularReferences1.kt"]}
// 2: CircularReferencesIssue
//   affectedFiles:
//     - pkg1/CircularReferences0.kt
//     - pkg1/CircularReferences1.kt
//     - pkg1/CircularReferences2.kt
//   refMatrix: {"matrix":[[0,1,0],[0,0,1],[1,0,0]],"nodes":["pkg1/CircularReferences0.kt","pkg1/CircularReferences1.kt","pkg1/CircularReferences2.kt"]}
