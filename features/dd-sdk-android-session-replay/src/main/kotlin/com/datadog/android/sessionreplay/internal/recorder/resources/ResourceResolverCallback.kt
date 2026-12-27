/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

internal interface ResourceResolverCallback {
    fun onSuccess(resourceId: String)

    fun onFailure()
}

/** Capacity refusal keeps a placeholder but can be retried when existing work completes. */
internal interface DeferredResourceResolverCallback : ResourceResolverCallback {
    fun onDeferred()
}

/** A queued legacy job can outlive both its snapshot and the quiet pass that could reuse its result. */
internal interface ImageWorkConsumer {
    fun isImageWorkUseful(): Boolean
}

internal fun ResourceResolverCallback.defer() {
    if (this is DeferredResourceResolverCallback) onDeferred() else onFailure()
}
