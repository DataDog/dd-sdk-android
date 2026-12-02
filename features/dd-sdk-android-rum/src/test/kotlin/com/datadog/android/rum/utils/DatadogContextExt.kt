/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.utils

import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature

internal fun DatadogContext.withProfilingContext(vararg entries: Pair<String, Any?>): DatadogContext {
    return copy(featuresContext = featuresContext + (Feature.PROFILING_FEATURE_NAME to mapOf(*entries)))
}
