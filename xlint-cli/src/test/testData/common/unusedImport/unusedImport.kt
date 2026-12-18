// PROCESSOR: com.github.tnoalex.processor.common.UnUsedImportProcessor

// FILE: pkg0/UnusedImport0.kt
package unusedimport.pkg0

import unusedimport.pkg2.* // EXPECT: 1
import java.util.jar.* // EXPECT: 2
import java.util.*
import unusedimport.pkg1.*

class UnusedImport0 {
    fun testInImport0(){
        val u0 = UnUsedImportJava()
        val u = ArrayList<Int>()
        val u1 = UnusedImport1()
        u1.testInImport1()
    }
}
// FILE: pkg1/UnusedImport1.kt
package unusedimport.pkg1

class UnusedImport1 {
    fun testInImport1(){
        println("hh")
    }
}
// FILE: pkg1/UnUsedImportJava.java
package unusedimport.pkg1;

import java.util.concurrent.*; // EXPECT: 3
import unusedimport.pkg2.*;
import java.util.*;

public class UnUsedImportJava {
    public static void inJava(){
        ArrayList<Integer> u = new ArrayList<>();
        UnusedImport2 u2 = new UnusedImport2();
        UnusedImportJava2 uj2 = new UnusedImportJava2();
    }
}
// FILE: pkg2/UnusedImport2.kt
package unusedimport.pkg2

import unusedimport.pkg1.UnusedImport1 // EXPECT: 4
class UnusedImport2 {

}
// FILE: pkg2/UnusedImportJava2.java
package unusedimport.pkg2;

public class UnusedImportJava2 {
}
// EXPECTATIONS:
// 1: UnusedImportIssue
//   affectedFiles:
//     - pkg0/UnusedImport0.kt
//   startColumn: 1
//   unusedImports:
//     - unusedimport.pkg2.*
// 2: UnusedImportIssue
//   affectedFiles:
//     - pkg0/UnusedImport0.kt
//   startColumn: 1
//   unusedImports:
//     - java.util.jar.*
// 3: UnusedImportIssue
//   affectedFiles:
//     - pkg1/UnUsedImportJava.java
//   startColumn: 1
//   unusedImports:
//     - java.util.concurrent.*;
// 4: UnusedImportIssue
//   affectedFiles:
//     - pkg2/UnusedImport2.kt
//   startColumn: 1
//   unusedImports:
//     - unusedimport.pkg1.UnusedImport1
