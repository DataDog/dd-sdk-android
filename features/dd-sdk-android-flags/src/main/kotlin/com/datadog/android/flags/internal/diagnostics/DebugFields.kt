/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.diagnostics

import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState

/** The debug form of a context. It never contains the assignment credential. */
internal fun EvaluationContext.debugFields(): Map<String, Any?> = mapOf(
    "targetingKey" to targetingKey,
    "attributes" to attributes.filterKeys { it != AssignmentAuthorization.ATTRIBUTE }
)

internal fun FlagsClientState.debugName(): String = when (this) {
    FlagsClientState.NotReady -> "NOT_READY"
    FlagsClientState.Ready -> "READY"
    FlagsClientState.Reconciling -> "RECONCILING"
    FlagsClientState.Stale -> "STALE"
    is FlagsClientState.Error -> "ERROR"
}

internal fun PrecomputedFlag.debugFields(): Map<String, Any?> = mapOf(
    "variationType" to variationType,
    "variationValue" to variationValue,
    "variationKey" to variationKey,
    "allocationKey" to allocationKey,
    "reason" to reason,
    "doLog" to doLog,
    "serialId" to serialId,
    "extraLogging" to extraLogging
)
