/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

/**
 * Whether this string has no unpaired surrogate, so UTF-8 encodes it exactly, as JavaScript's `isWellFormed()`
 * checks. Kotlin's UTF-8 encoder replaces an unpaired surrogate with `?`, so a hash of such a string would be the
 * hash of another string.
 */
internal fun String.isWellFormedUnicode(): Boolean {
    var index = 0
    var isWellFormed = true
    while (isWellFormed && index < length) {
        val char = this[index]
        isWellFormed = when {
            char.isHighSurrogate() -> {
                index++
                index < length && this[index].isLowSurrogate()
            }
            else -> !char.isLowSurrogate()
        }
        index++
    }
    return isWellFormed
}
