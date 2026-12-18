// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.ProvideImmutableCollectionProcessor

// FILE: java/ProviderInJava.java
package provideImmutableCollection.java;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ProviderInJava {
    public static List<String> pInJava() {
        return Collections.unmodifiableList(List.of("1","2","3"));
    }

    public static List<String> pmInJava() {
        return List.of();
    }
}
// FILE: java/UseInJava.java
package provideImmutableCollection.java;

import provideImmutableCollection.kotlin.ProviderInKotlinKt;

public class UseInJava {
    public void uInJava(){
        var list = ProviderInKotlinKt.pInKotlin(); // EXPECT: 1
        System.out.println(list);
    }
}
// FILE: kotlin/provideImmutableCollection/kotlin/ProviderInKotlin.kt
package provideImmutableCollection.kotlin

fun pInKotlin(): List<String> {
    return listOf("1", "2", "3")
}
// FILE: kotlin/provideImmutableCollection/kotlin/UseInKotlin.kt
package provideImmutableCollection.kotlin

import provideImmutableCollection.java.ProviderInJava

fun uInKotlin(){
    val list0 = ProviderInJava.pmInJava()
    val list = ProviderInJava.pInJava()
    println(list)
}
// EXPECTATIONS:
// 1: ProvideImmutableCollectionIssue
//   affectedFiles:
//     - java/UseInJava.java
//     - kotlin/provideImmutableCollection/kotlin/ProviderInKotlin.kt
//   content: ProviderInKotlinKt.pInKotlin()
//   isFunction: true
//   isProperty: false
//   providerKtElementFqName: provideImmutableCollection.kotlin.pInKotlin
//   startColumn: 20
//   useJavaClassFqName: provideImmutableCollection.java.UseInJava
