// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.IgnoredExceptionProcessor

// FILE: ProviderInKotlin.kt
package ignoreException

import java.io.IOException


fun inKotlin(parm:Int): String {
    if (parm > 10) return parm.toString()
    throw IOException() // EXPECT: 1
}

@Throws(IOException::class)
fun inKotlinThrow(){
    throw IOException("")
}

class MyException : Exception(){

}
// FILE: UseInJava.java
package ignoreException;

import java.io.IOException;

public class UseInJava {
    public static void main(String[] args) {
        String s = ProviderInKotlinKt.inKotlin(11);
    }

    public void useThrows() throws IOException {
        ProviderInKotlinKt.inKotlinThrow();
    }
}
// EXPECTATIONS:
// 1: IgnoredExceptionIssue
//   affectedFiles:
//     - ProviderInKotlin.kt
//   calledByJava: true
//   content: throw IOException()
//   ignoredExceptions: java.io.IOException
//   startColumn: 5
