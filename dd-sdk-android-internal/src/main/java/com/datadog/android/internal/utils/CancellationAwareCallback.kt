/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.utils

/**
 * A completion callback whose caller can request cooperative cancellation.
 * The producer still completes with the appropriate cancellation result.
 */
interface CancellationAwareCallback<in T> : (T) -> Unit {
    /** Whether the producer should skip queued work or stop at its next checkpoint. */
    fun shouldStop(): Boolean
}
