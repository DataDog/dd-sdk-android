/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import com.datadog.android.flags.internal.selection.CanonicalFlagSelection
import com.datadog.android.flags.model.EvaluationContext

internal data class FlagsStateEntry(
    val evaluationContext: EvaluationContext,
    val flags: Map<String, PrecomputedFlag>,
    val lastUpdateTimestamp: Long,
    val observeFullEvaluationData: Boolean = false,
    val obfuscation: FlagKeyObfuscation? = null,
    val flagSelection: CanonicalFlagSelection? = null,
    // True when the flags were received with an assignment token; null for entries written before the marker.
    val assignmentAuthorized: Boolean? = null,
    // The backend configuration that fetched the flags (see BackendScope); null for entries written before it.
    val backendScope: String? = null,
    val responseSigningCacheScope: String? = null
)
