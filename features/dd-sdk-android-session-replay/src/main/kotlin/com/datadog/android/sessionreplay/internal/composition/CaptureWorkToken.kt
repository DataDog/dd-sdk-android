/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.lint.InternalApi
import java.util.concurrent.atomic.AtomicBoolean

/** Callback identity allocated from, and invalidated with, one generation scope. */
@InternalApi
class CaptureWorkToken internal constructor(
    private val context: CaptureGenerationContext,
    private val registry: GenerationWorkRegistry
) {
    private val valid = AtomicBoolean(true)

    /** Whether this token can still contribute to its active capture generation. */
    fun isValid(): Boolean = valid.get() && context.isActive()

    /** Releases this work once; true only when released for a generation that remains active. */
    fun complete(): Boolean {
        if (!valid.compareAndSet(true, false)) return false
        registry.release(this)
        return context.isActive()
    }

    internal fun invalidate() {
        valid.set(false)
    }
}
