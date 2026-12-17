package initializerNullability

private val value = JavaProvider.value()

fun useLocal(): String {
    val local = JavaProvider.value()
    return local
}

fun useProperty(): String = value
