// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.UncertainNullablePlatformTypeProcessor

// FILE: src/main/java/unclearPlantformCaller/A.java
package unclearPlantformCaller;

public class A {
    public static <T> T func(T t) {
        return t;
    }

    public void func1() {}
}
// FILE: src/main/kotlin/unclearPlantformCaller/main.kt
package unclearPlantformCaller

class Test {
    fun func() {
        val streamAllBytes = javaClass.getResourceAsStream("route_guide_db.json").readAllBytes() // EXPECT: 1
        A.func(A()).func1() // EXPECT: 2
        A.func(A())!!.func1() // EXPECT: 3
        (A.func(A())!!).func1() // EXPECT: 4
    }
}
// EXPECTATIONS:
// 1: UncertainNullablePlatformCallerIssue
//   affectedFiles:
//     - src/main/kotlin/unclearPlantformCaller/main.kt
//   anchor: {"language":"java","owner":"java.lang.Class","kind":"method","name":"getResourceAsStream","descriptor":"(Ljava/lang/String;)Ljava/io/InputStream;"}
//   anchorRole: receiver
//   caller: "javaClass.getResourceAsStream(\"route_guide_db.json\")"
//   content: "javaClass.getResourceAsStream(\"route_guide_db.json\")"
//   smartCastedActualType: no smart cast
//   startColumn: 30
// 2: UncertainNullablePlatformCallerIssue
//   affectedFiles:
//     - src/main/kotlin/unclearPlantformCaller/main.kt
//   anchor: {"language":"java","owner":"unclearPlantformCaller.A","kind":"method","name":"func","descriptor":"(Ljava/lang/Object;)Ljava/lang/Object;"}
//   anchorRole: receiver
//   caller: A.func(A())
//   content: A.func(A())
//   smartCastedActualType: no smart cast
//   startColumn: 9
// 3: NonNullAssertionOnPlatformTypeIssue
//   affectedFiles:
//     - src/main/kotlin/unclearPlantformCaller/main.kt
//   anchor: {"language":"java","owner":"unclearPlantformCaller.A","kind":"method","name":"func","descriptor":"(Ljava/lang/Object;)Ljava/lang/Object;"}
//   anchorRole: base
//   content: A.func(A())!!
//   startColumn: 9
// 4: NonNullAssertionOnPlatformTypeIssue
//   affectedFiles:
//     - src/main/kotlin/unclearPlantformCaller/main.kt
//   anchor: {"language":"java","owner":"unclearPlantformCaller.A","kind":"method","name":"func","descriptor":"(Ljava/lang/Object;)Ljava/lang/Object;"}
//   anchorRole: base
//   content: A.func(A())!!
//   startColumn: 10
