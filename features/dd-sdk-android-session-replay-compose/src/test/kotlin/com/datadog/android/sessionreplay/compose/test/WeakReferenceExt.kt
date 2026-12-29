/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.test

import java.lang.ref.WeakReference

private const val GC_ATTEMPTS = 10

internal fun WeakReference<*>.awaitCollection() {
    repeat(GC_ATTEMPTS) {
        if (get() != null) System.gc()
    }
}
