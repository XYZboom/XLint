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

    public void twoMissingParams(String first, List<String> second) { // EXPECT: 2, 3
    }

    @NotNull
    public String annotatedReturn() { // OK: JetBrains @NotNull is recognized
        return "";
    }

    public String missingReturn() { // EXPECT: 4
        return "";
    }

    @NotNull
    public List<String> annotatedReturnWithParam(@Nullable String name) { // OK
        return null;
    }

    public void annotatedParam(@Nullable String name) { // OK: void return has no nullability position
    }

    public void missingParam(String name) { // EXPECT: 5
    }

    public void partiallyAnnotated(@NotNull String first, String second) { // EXPECT: 6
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

    @Deprecated
    public String deprecatedButMissing() { // EXPECT: 7
        return "";
    }

    @NotNull
    public List<String> returnAnnotatedButParamMissing(String value) { // EXPECT: 8
        return null;
    }

    @annos.CustomNullable
    public String customNullableReturn() { // EXPECT: 9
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

    public void missing(String name) { // EXPECT: 13
    }
}
// FILE: demo/UnmarkedExample.java
package demo;

class UnmarkedExample {
    public String missingInUnmarkedClass() { // EXPECT: 12
        return "";
    }
}
// EXPECTATIONS:
// 1: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   anchor: {"language":"java","owner":"demo.Example","kind":"constructor","name":"Example","descriptor":"(Ljava/lang/String;I)V"}
//   anchorRole: parameter
//   classFqName: demo.Example
//   functionName: Example
//   parameterIndex: 0
//   parameterName: name
//   startColumn: 27
//   target: parameter
// 2: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   anchor: {"language":"java","owner":"demo.Example","kind":"method","name":"twoMissingParams","descriptor":"(Ljava/lang/String;Ljava/util/List;)V"}
//   anchorRole: parameter
//   classFqName: demo.Example
//   functionName: twoMissingParams
//   parameterIndex: 0
//   parameterName: first
//   startColumn: 41
//   target: parameter
// 3: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   anchor: {"language":"java","owner":"demo.Example","kind":"method","name":"twoMissingParams","descriptor":"(Ljava/lang/String;Ljava/util/List;)V"}
//   anchorRole: parameter
//   classFqName: demo.Example
//   functionName: twoMissingParams
//   parameterIndex: 1
//   parameterName: second
//   startColumn: 61
//   target: parameter
// 4: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   anchor: {"language":"java","owner":"demo.Example","kind":"method","name":"missingReturn","descriptor":"()Ljava/lang/String;"}
//   anchorRole: return
//   classFqName: demo.Example
//   functionName: missingReturn
//   startColumn: 12
//   target: return
// 5: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: missingParam
//   parameterIndex: 0
//   parameterName: name
//   startColumn: 37
//   target: parameter
// 6: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: partiallyAnnotated
//   parameterIndex: 1
//   parameterName: second
//   startColumn: 66
//   target: parameter
// 7: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: deprecatedButMissing
//   startColumn: 12
//   target: return
// 8: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: returnAnnotatedButParamMissing
//   parameterIndex: 0
//   parameterName: value
//   startColumn: 63
//   target: parameter
// 9: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: customNullableReturn
//   startColumn: 12
//   target: return
// 10: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   anchor: {"language":"java","owner":"demo.Example","kind":"field","name":"missingField","descriptor":"Ljava/lang/String;"}
//   anchorRole: field
//   classFqName: demo.Example
//   functionName: missingField
//   startColumn: 19
//   target: field
// 11: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/Example.java
//   classFqName: demo.Example
//   functionName: missingListField
//   startColumn: 25
//   target: field
// 12: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/UnmarkedExample.java
//   classFqName: demo.UnmarkedExample
//   functionName: missingInUnmarkedClass
//   startColumn: 12
//   target: return
// 13: MissingNullabilityAnnotationIssue
//   affectedFiles:
//     - demo/UnresolvedAnnotationExample.java
//   classFqName: demo.UnresolvedAnnotationExample
//   functionName: missing
//   parameterIndex: 0
//   parameterName: name
//   startColumn: 32
//   target: parameter
