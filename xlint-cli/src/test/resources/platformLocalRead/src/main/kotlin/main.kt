import JavaApi.Foo

fun takesNonNull(value: Foo) {}

fun inferredLocal() {
    val v = JavaApi.get()
    takesNonNull(v)
}

fun direct() {
    takesNonNull(JavaApi.get())
}

fun asserted() {
    val v: Foo? = JavaApi.get()
    takesNonNull(v!!)
}

fun guarded() {
    val v = JavaApi.get()
    if (v != null) takesNonNull(v)
}

fun reassignedPlatform() {
    var v = JavaApi.get()
    v = JavaApi.other()
    takesNonNull(v)
}

fun reassignedNonNull() {
    var v = JavaApi.get()
    v = Foo()
    takesNonNull(v)
}

fun otherRequirements(): Foo {
    val v = JavaApi.get()
    var target: Foo = v
    target = v
    return v
}
