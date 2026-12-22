package com.github.tnoalex.issues

import com.github.tnoalex.formatter.UnpackIgnore
import com.github.tnoalex.utils.getMemberProperties
import com.github.tnoalex.utils.invokePropertyGetter
import com.github.tnoalex.utils.isAnnotatedWith

fun Issue.unpackingIssue(): LinkedHashMap<String, Any> {
    val propertyMap = LinkedHashMap<String, Any>()
    getMemberProperties(this::class).forEach {
        if (it.isAnnotatedWith(UnpackIgnore::class)) return@forEach
        propertyMap[it.name] = invokePropertyGetter(this, it) ?: return@forEach
    }
    startPosition?.let {
        propertyMap["startLine"] = it.first
        propertyMap["startColumn"] = it.second
    }
    anchor?.let {
        propertyMap["anchor"] = it.toReportMap()
    }
    anchorRole?.let {
        propertyMap["anchorRole"] = it
    }
    return propertyMap
}