package initializerNullabilityNegative

private val nullable: String? = JavaProvider.value()

fun assertNullable(): String = nullable!!

var mutable: String? = JavaProvider.value()

fun reassignNullAndAssert(): String {
    mutable = null
    return mutable!!
}

var mutablePlatform = JavaProvider.value()

fun reassignPlatformNullAndAssert(): String {
    mutablePlatform = null
    return mutablePlatform!!
}
