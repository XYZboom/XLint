package io.github.xyzboom.xlint.analysis

import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin

fun KaCallableSymbol.isJavaCallable(): Boolean {
    return origin == KaSymbolOrigin.JAVA_LIBRARY || origin == KaSymbolOrigin.JAVA_SOURCE
}
