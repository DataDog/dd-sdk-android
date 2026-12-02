/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.flags.model.ResolutionReason

/**
 * Builds the [ResolutionDetails] that [DatadogFlagsClient] reports for a precomputed flag.
 *
 * The evaluation-only core uses the same functions, so both report values, errors and metadata the same way.
 * The core passes no [InternalLogger], because it sends no logs or telemetry.
 */
internal object PrecomputedFlagResolution {

    /** Why a flag value could not be read as the requested type. */
    data class ReadError(val errorCode: ErrorCode, val errorMessage: String)

    /**
     * Maps a [FlagValueConverter.convert] failure to [ErrorCode.TYPE_MISMATCH] for a [TypeMismatchException], and
     * to [ErrorCode.PARSE_ERROR] otherwise.
     */
    fun readError(
        flagKey: String,
        defaultValue: Any,
        variationValue: String,
        exception: Throwable,
        internalLogger: InternalLogger?
    ): ReadError = when (exception) {
        is TypeMismatchException -> ReadError(ErrorCode.TYPE_MISMATCH, exception.message ?: "Type mismatch")

        is UnsupportedVariationTypeException ->
            ReadError(ErrorCode.PARSE_ERROR, exception.message ?: "Unsupported variation type")

        else -> {
            val typeName = FlagValueConverter.getTypeName(defaultValue::class)
            val errorMessage = "Failed to parse value '$variationValue' as $typeName"
            internalLogger?.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { "Flag '$flagKey': $errorMessage - ${exception.message}" }
            )
            ReadError(ErrorCode.PARSE_ERROR, errorMessage)
        }
    }

    fun <T : Any> success(
        precomputedFlag: PrecomputedFlag,
        value: T,
        observeFullEvaluationData: Boolean,
        internalLogger: InternalLogger?
    ): ResolutionDetails<T> = ResolutionDetails(
        value = value,
        variant = precomputedFlag.variationKey.takeIf { it.isNotBlank() },
        reason = parseReason(precomputedFlag.reason, internalLogger),
        errorCode = null,
        errorMessage = null,
        flagMetadata = buildMetadata(precomputedFlag, observeFullEvaluationData)
    )

    fun <T : Any> error(
        flagKey: String,
        defaultValue: T,
        errorCode: ErrorCode,
        errorMessage: String,
        observeFullEvaluationData: Boolean
    ): ResolutionDetails<T> = ResolutionDetails(
        value = defaultValue,
        variant = null,
        reason = ResolutionReason.ERROR,
        errorCode = errorCode,
        errorMessage = "Flag '$flagKey': $errorMessage",
        flagMetadata = mapOf(OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY to observeFullEvaluationData)
    )

    private fun buildMetadata(precomputedFlag: PrecomputedFlag, observeFullEvaluationData: Boolean): Map<String, Any> {
        val metadata = mutableMapOf<String, Any>()
        precomputedFlag.extraLogging.keys().forEach { key ->
            val value = precomputedFlag.extraLogging.opt(key)
            when (value) {
                is String, is Number, is Boolean -> if (!key.startsWith(RESERVED_METADATA_PREFIX)) metadata[key] = value
            }
        }
        if (precomputedFlag.allocationKey.isNotBlank()) {
            metadata["allocationKey"] = precomputedFlag.allocationKey
        }
        metadata[OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY] = observeFullEvaluationData
        precomputedFlag.features.forEach { feature ->
            if (SplitFeature.DESTINATION_HOOK in feature.destinations) {
                metadata[HOOK_FEATURE_METADATA_PREFIX + feature.key] = feature.value
            }
        }
        return metadata
    }

    private fun parseReason(reasonString: String, internalLogger: InternalLogger?): ResolutionReason? {
        if (reasonString.isBlank()) {
            return null
        }

        return try {
            ResolutionReason.valueOf(reasonString)
        } catch (e: IllegalArgumentException) {
            internalLogger?.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.TELEMETRY,
                { "Unknown resolution reason: $reasonString - ${e.message}" }
            )
            // Unknown reason string - return null
            null
        }
    }

    private const val OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY = "__dd_observe_full_evaluation_data"
    private const val RESERVED_METADATA_PREFIX = "__dd_"
    private const val HOOK_FEATURE_METADATA_PREFIX = "__dd_feature."
}
