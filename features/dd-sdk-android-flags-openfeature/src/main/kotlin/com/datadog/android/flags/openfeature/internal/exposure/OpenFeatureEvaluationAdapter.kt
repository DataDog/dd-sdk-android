/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.exposure

import com.datadog.android.flags._FlagsInternalProxy
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.FlagValueType

internal fun FlagEvaluationDetails<Any>.toDatadogDetails(
    type: FlagValueType
): _FlagsInternalProxy.OpenFeatureEvaluationDetails = _FlagsInternalProxy.OpenFeatureEvaluationDetails(
    flagKey = flagKey,
    value = value,
    valueType = type.name,
    variant = variant,
    reason = reason,
    errorCode = errorCode?.name,
    errorMessage = errorMessage,
    metadata = metadata.reader()
)

@Suppress("UnsafeThirdPartyFunctionCall")
private fun EvaluationMetadata.reader() = _FlagsInternalProxy.FlagMetadataReader { key ->
    getString(key) ?: getBoolean(key) ?: getInt(key) ?: getDouble(key)
}
