// PROCESSOR: com.github.tnoalex.processor.common.TooManyParametersProcessor

// FILE: pkg0/TooManyParams.java
package toomanyparams.pkg0;

import java.io.File;
import java.util.ArrayList;

public class TooManyParamsJava {
    public void test(Integer a, Boolean b, ArrayList<Integer> c, File d, Class<?> e, Double f, Float g) { // EXPECT: 1
    }
}
// FILE: pkg0/TooManyParams0.kt
package toomanyparams.pkg0

import org.jetbrains.annotations.NotNull

class TooManyParams0 {
    fun funP0( // EXPECT: 2
        vararg p0: String,
        @NotNull p1: Int,
        p2: Double,
        p3: List<Int>,
        p4: (String,Int)->Unit,
        p5: Int,
        p6: ArrayList<Int>,
        p7: Array<Int>
    ) {
        p6.add(p1)
        p7[0] = p3[3]
        if (p2 > p5) {
            println()
        }

    }
}
// FILE: pkg1/TooManyParams1.kt
package toomanyparams.pkg1

typealias Person = (String, Int) -> Unit
fun funP1( // EXPECT: 3
    p0: String,
    p1: Int,
    p2: Double,
    p3: List<Int>,
    p4: HashMap<String, String>,
    p5: Int,
    p6: ArrayList<Int>,
    p7: Person,
) {
    p6.add(p1)
    p4[p0] = "111"
    if (p2 > p5) {
        println()
    }

}
// EXPECTATIONS:
// 1: ExcessiveParamsIssue
//   affectedFiles:
//     - pkg0/TooManyParams.java
//   arity: 7
//   functionSignature: test(Integer a,Boolean b,ArrayList<Integer> c,File d,Class<?> e,Double f,Float g)
//   startColumn: 5
// 2: ExcessiveParamsIssue
//   affectedFiles:
//     - pkg0/TooManyParams0.kt
//   arity: 8
//   functionSignature: toomanyparams.pkg0.TooManyParams0.funP0(p0,p1,p2,p3,p4,p5,p6,p7)
//   startColumn: 5
// 3: ExcessiveParamsIssue
//   affectedFiles:
//     - pkg1/TooManyParams1.kt
//   arity: 8
//   functionSignature: toomanyparams.pkg1.funP1(p0,p1,p2,p3,p4,p5,p6,p7)
//   startColumn: 1
