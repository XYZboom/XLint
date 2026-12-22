// PROCESSOR: com.github.tnoalex.processor.kotlin.withJava.KotlinInheritJavaNullabilityInconsistencyProcessor

// FILE: org/jspecify/annotations/Nullable.java
package org.jspecify.annotations;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.TYPE_USE)
@Retention(RetentionPolicy.CLASS)
public @interface Nullable {}
// FILE: org/jspecify/annotations/NonNull.java
package org.jspecify.annotations;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.TYPE_USE)
@Retention(RetentionPolicy.CLASS)
public @interface NonNull {}
// FILE: java/JavaBase.java
package inherit.java;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

public interface JavaBase {
    @Nullable
    Object invoke(
        @NonNull Object proxy,
        @NonNull Object method,
        @Nullable Object[] args
    );
}
// FILE: kotlin/Sub.kt
package inherit.kotlin

import inherit.java.JavaBase

class Sub : JavaBase {
    override fun invoke(
        proxy: Any,
        method: Any,
        args: Array<Any>, // EXPECT: 1
    ): Any = args.size // EXPECT: 2
}
// EXPECTATIONS:
// 1: KotlinInheritJavaNullabilityInconsistencyIssue
//   affectedFiles:
//     - kotlin/Sub.kt
//   classFqName: inherit.kotlin.Sub
//   functionName: invoke
//   parameterIndex: 2
//   returnTypeInconsistent: false
//   startColumn: 9
// 2: KotlinInheritJavaNullabilityInconsistencyIssue
//   affectedFiles:
//     - kotlin/Sub.kt
//   classFqName: inherit.kotlin.Sub
//   functionName: invoke
//   returnTypeInconsistent: true
//   startColumn: 8
