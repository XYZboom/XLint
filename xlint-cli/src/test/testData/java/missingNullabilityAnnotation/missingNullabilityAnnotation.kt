// PROCESSOR: com.github.tnoalex.processor.java.MissingNullabilityAnnotationProcessor
// CONFIDENCE: EXTREMELY_LOW

// FILE: org/jetbrains/annotations/NotNull.java
package org.jetbrains.annotations;
import java.lang.annotation.*;
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.FIELD, ElementType.TYPE_USE})
@Retention(RetentionPolicy.CLASS)
public @interface NotNull {}
// FILE: org/jetbrains/annotations/Nullable.java
package org.jetbrains.annotations;
import java.lang.annotation.*;
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.FIELD, ElementType.TYPE_USE})
@Retention(RetentionPolicy.CLASS)
public @interface Nullable {}
// FILE: javax/annotation/CheckForNull.java
package javax.annotation;
import java.lang.annotation.*;
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
@Retention(RetentionPolicy.CLASS)
public @interface CheckForNull {}
// FILE: androidx/annotation/RecentlyNonNull.java
package androidx.annotation;
import java.lang.annotation.*;
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
@Retention(RetentionPolicy.CLASS)
public @interface RecentlyNonNull {}
// FILE: org/checkerframework/checker/nullness/qual/PolyNull.java
package org.checkerframework.checker.nullness.qual;
import java.lang.annotation.*;
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
@Retention(RetentionPolicy.CLASS)
public @interface PolyNull {}
// FILE: lombok/NonNull.java
package lombok;
import java.lang.annotation.*;
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
@Retention(RetentionPolicy.CLASS)
public @interface NonNull {}
// FILE: org/jspecify/annotations/NullMarked.java
package org.jspecify.annotations;
import java.lang.annotation.*;
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.PACKAGE})
@Retention(RetentionPolicy.CLASS)
public @interface NullMarked {}
// FILE: org/jspecify/annotations/Nullable.java
package org.jspecify.annotations;
import java.lang.annotation.*;
@Target(ElementType.TYPE_USE)
@Retention(RetentionPolicy.CLASS)
public @interface Nullable {}
// FILE: annos/CustomNullable.java
package annos;
import java.lang.annotation.*;
@Target({ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
@Retention(RetentionPolicy.CLASS)
public @interface CustomNullable {}
// FILE: demo/Example.java
package demo;

import androidx.annotation.RecentlyNonNull;
import java.util.List;
import javax.annotation.CheckForNull;
import lombok.NonNull;
import org.checkerframework.checker.nullness.qual.PolyNull;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class Example {
    public Example(@Nullable String name) { // OK: parameter annotation satisfies constructor
    }

    public Example(String name, int count) { // EXPECT: 1
    }

    @NotNull
    public String annotatedReturn() { // OK: JetBrains @NotNull is recognized
        return "";
    }

    public String missingReturn() { // EXPECT: 2
        return "";
    }

    @NotNull
    public List<String> annotatedReturnWithParam(@Nullable String name) { // OK
        return null;
    }

    public void annotatedParam(@Nullable String name) { // OK: void return has no nullability position
    }

    public void missingParam(String name) { // EXPECT: 3
    }

    public void partiallyAnnotated(@NotNull String first, String second) { // EXPECT: 4
    }

    public void primitiveOnly(int count, long total) { // OK: primitives need no annotation
    }

    public @org.jspecify.annotations.Nullable String jspecifyTypeUseReturn() { // OK: type-use annotation is recognized
        return null;
    }

    public void jspecifyTypeUseParam(@org.jspecify.annotations.Nullable String name) { // OK
    }

    @RecentlyNonNull
    public Object recentlyAnnotatedReturn() { // OK: AndroidX annotation is recognized
        return new Object();
    }

    public void checkForNullParam(@CheckForNull Object value) { // OK: JSR-305 annotation is recognized
    }

    public void polyNullParam(@PolyNull String value) { // OK: Checker annotation is recognized
    }

    public void lombokNonNullParam(@NonNull String value) { // OK: Lombok annotation is recognized
    }

    @Deprecated // EXPECT: 5
    public String deprecatedButMissing() {
        return "";
    }

    @NotNull // EXPECT: 6
    public List<String> returnAnnotatedButParamMissing(String value) {
        return null;
    }

    @annos.CustomNullable // EXPECT: 7
    public String customNullableReturn() {
        return "";
    }

    public String missingField; // EXPECT: 10

    @Nullable
    public String annotatedField;

    @Nullable
    public List<String> annotatedListField;

    public List<String> missingListField; // EXPECT: 11

    public int primitiveField;

    @org.jspecify.annotations.Nullable
    public String jspecifyField;
}
// FILE: demo/MarkedExample.java
package demo;

import org.jspecify.annotations.NullMarked;

@NullMarked
class MarkedExample {
    public String defaultNonNullField;

    public String defaultNonNull() { // OK: @NullMarked supplies default nullability
        return "";
    }

    public void defaultParam(String value) { // OK
    }
}
// FILE: demo/EnumExample.java
package demo;

enum EnumExample {
    VALUE,
    OTHER
}
// FILE: demo/UnresolvedAnnotationExample.java
package demo;

import android.support.annotation.Nullable;

class UnresolvedAnnotationExample {
    public UnresolvedAnnotationExample(@Nullable String name) { // OK: unresolved import resolves via FQN import
    }

    public void missing(String name) { // EXPECT: 9
    }
}
// FILE: demo/UnmarkedExample.java
package demo;

class UnmarkedExample {
    public String missingInUnmarkedClass() { // EXPECT: 8
        return "";
    }
}
// EXPECTATIONS:
// 1: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: Example
// 2: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: missingReturn
// 3: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: missingParam
// 4: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: partiallyAnnotated
// 5: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: deprecatedButMissing
// 6: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: returnAnnotatedButParamMissing
// 7: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: customNullableReturn
// 8: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/UnmarkedExample.java
//   classFqName: demo.UnmarkedExample
//   functionName: missingInUnmarkedClass
// 9: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/UnresolvedAnnotationExample.java
//   classFqName: demo.UnresolvedAnnotationExample
//   functionName: missing
// 10: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: missingField
// 11: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: missingListField
