/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.data

/** The feature uses accepted batches as dependencies for later uploads. */
interface OrderedBatchUpload {
    /** Called on the upload worker with the accepted events' local metadata before the batch is removed. */
    fun onBatchAccepted(eventMetadata: List<ByteArray>)
}
