/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.privacy.TrackingConsent
import com.datadog.tools.annotation.NoOpImplementation

@NoOpImplementation
internal interface EventsProcessor {
    fun updateTrackingConsent(previousConsent: TrackingConsent?, newConsent: TrackingConsent)

    /** Returns whether this exact exposure assignment is already recorded, without mutating the cache. */
    fun isExposureRecorded(
        flagKey: String,
        context: EvaluationContext,
        allocationKey: String,
        variantKey: String,
        serialId: Long?
    ): Boolean = false

    /** Records an exposure whose earlier non-mutating cache verdict admitted it. */
    fun admitExposure(
        flagKey: String,
        context: EvaluationContext,
        allocationKey: String,
        variantKey: String,
        serialId: Long?,
        features: Map<String, Any>
    ): Boolean = false

    /**
     * Records the exposure and writes it when it was not recorded yet.
     * @return true if the same exposure was already recorded for this subject.
     */
    fun processEvent(flagKey: String, context: EvaluationContext, data: UnparsedFlag): Boolean
}
