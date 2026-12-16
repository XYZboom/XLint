// PROCESSOR: com.github.tnoalex.processor.kotlin.ObjectExtendsThrowableProcessor

// FILE: ObjectImplementThrowable.kt
package objectExtendsThrowable // EXPECT-FILE: 1

import java.lang.RuntimeException

object ExtendsThrowable : RuntimeException() {

}


object NotExtendsThrowable {

}

class ClassExtendsThrowable : RuntimeException {

}
// EXPECTATIONS:
// 1: ObjectExtendsThrowableIssue
//   affectedFiles:
//     - ObjectImplementThrowable.kt
//   objectFqName: objectExtendsThrowable.ExtendsThrowable
