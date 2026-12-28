/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.storage

import com.datadog.android.sessionreplay.internal.processor.EnrichedResource

internal class NoOpResourcesWriter : ResourcesWriter {
    override fun write(enrichedResource: EnrichedResource) {
        // no-op
    }

    override fun write(enrichedResource: EnrichedResource, onResult: (Boolean) -> Unit) {
        onResult(false)
    }
}
