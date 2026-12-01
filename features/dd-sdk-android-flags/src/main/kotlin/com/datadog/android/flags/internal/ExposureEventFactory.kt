/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.flags.internal.model.ExposureEvent
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.model.forDestination
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag

/**
 * Builds the exposure event of [flag] for [flagKey] and the subject [context], with the split features routed to
 * exposures. The event time, [timestamp], is in milliseconds since the epoch.
 */
internal fun buildExposureEvent(
    flagKey: String,
    context: EvaluationContext,
    flag: UnparsedFlag,
    timestamp: Long
): ExposureEvent = ExposureEvent(
    timestamp = timestamp,
    allocation = ExposureEvent.Identifier(flag.allocationKey),
    flag = ExposureEvent.Identifier(flagKey),
    variant = ExposureEvent.Identifier(flag.variationKey),
    subject = ExposureEvent.Subject(
        id = context.targetingKey,
        attributes = ExposureEvent.Attributes(
            additionalProperties = context.attributes.toMutableMap()
        )
    ),
    serialId = flag.serialId,
    features = (flag as? PrecomputedFlag)?.features
        ?.forDestination(SplitFeature.DESTINATION_EXPOSURE)
        ?.takeIf { it.isNotEmpty() }
        ?.let { ExposureEvent.Features(it.toMutableMap<String, Any?>()) }
)
