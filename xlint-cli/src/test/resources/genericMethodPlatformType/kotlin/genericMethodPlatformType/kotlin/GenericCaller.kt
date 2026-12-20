package genericMethodPlatformType.kotlin

import genericMethodPlatformType.java.GenericHolder

fun useGenericHolder(holder: GenericHolder) {
    val value: CharSequence = holder.value()
    println(value)
}
