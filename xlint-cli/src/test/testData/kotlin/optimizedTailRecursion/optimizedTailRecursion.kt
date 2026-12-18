// PROCESSOR: com.github.tnoalex.processor.kotlin.TailRecursionProcessor

// FILE: TailRecursionSample0.kt
package optimizedTailRecursion

fun factorial0(n: Int, acc: Int = 1): Int { // EXPECT: 1
    if (n != 0) {
        return factorial0(n - 1, acc * n)
    }
    return acc + 1
}


fun factorial1(n: Int, acc: Int = 1): Int {
    if (n != 0) {
        return factorial1(n - 1, acc * n) + 2
    }
    return acc + 1
}

tailrec fun factorial2(n: Int, acc: Int = 1): Int {
    if (n == 0) {
        return acc + 1
    }
    return factorial2(n - 1, acc * n)
}

fun factorial3(n: Int, acc: Int = 1): Int {
    if (n != 0) {
        return factorial3(n - 1, acc * n) + factorial2(n + 1, acc)
    }
    return acc + 1
}

fun factorial4(n: Int, acc: Int = 1): Int { // EXPECT: 2
    return if (n > 10) {
        factorial4(n - 1, acc * n)
    } else if (n < 10) {
        factorial4(n - 2, acc * n)
    } else if (n > 0 && n < 10) {
        factorial4(n - 3, acc * n)
    } else acc + 1
}
// EXPECTATIONS:
// 1: OptimizedTailRecursionIssue
//   affectedFiles:
//     - TailRecursionSample0.kt
//   functionSignature: optimizedTailRecursion.factorial0(n,acc)
//   startColumn: 1
// 2: OptimizedTailRecursionIssue
//   affectedFiles:
//     - TailRecursionSample0.kt
//   functionSignature: optimizedTailRecursion.factorial4(n,acc)
//   startColumn: 1
