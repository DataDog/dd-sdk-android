/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.trace.internal.net

import androidx.annotation.FloatRange
import com.datadog.android.core.internal.sampling.DeterministicSampler
import com.datadog.android.lint.InternalApi
import com.datadog.android.trace.api.span.DatadogSpan

/**
 * A [DeterministicSampler] using the TraceID of a Span (or the RUM session ID when present)
 * to compute the sampling decision.
 *
 * @param sampleRate Sample rate to use, in the range [0;100].
 */
@InternalApi
class DeterministicTraceSampler(
    @FloatRange(from = 0.0, to = 100.0) sampleRate: Float
) : DeterministicSampler<DatadogSpan>(
    SpanSamplingIdProvider::provideId,
    sampleRate
)
