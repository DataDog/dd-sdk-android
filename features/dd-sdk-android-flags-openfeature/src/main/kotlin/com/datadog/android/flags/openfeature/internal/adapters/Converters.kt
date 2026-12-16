/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.adapters

import com.datadog.android.flags._FlagsCoreInternalProxy
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.flags.openfeature.internal.exposure.ExposureMetadata
import dev.openfeature.kotlin.sdk.Builder
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.ProviderEvaluation
import dev.openfeature.kotlin.sdk.Value
import dev.openfeature.kotlin.sdk.exceptions.OpenFeatureError
import kotlin.time.ExperimentalTime
import dev.openfeature.kotlin.sdk.EvaluationContext as OpenFeatureEvaluationContext
import dev.openfeature.kotlin.sdk.exceptions.ErrorCode as OpenFeatureErrorCode

/**
 * Converts an OpenFeature [EvaluationContext] to a Datadog [EvaluationContext].
 */
internal fun OpenFeatureEvaluationContext.toDatadogEvaluationContext(
    experimentationOptOutEnabled: Boolean = false
): EvaluationContext {
    val targetingKey = this.getTargetingKey()

    val stringAttributes = this.asMap()
        .mapNotNull { (key, value) ->
            if (key == ASSIGNMENT_TOKEN_ATTRIBUTE && value == Value.Null) {
                null
            } else if (key == ASSIGNMENT_TOKEN_ATTRIBUTE && value !is Value.String) {
                // Native validation removes this reserved field and emits the same safe warning as native callers.
                key to INVALID_ASSIGNMENT_TOKEN_SENTINEL
            } else if (
                experimentationOptOutEnabled &&
                key == EXPERIMENTATION_OPT_OUT_ATTRIBUTE &&
                value !is Value.String
            ) {
                // Preserve invalid typed input as an invalid timestamp for native validation.
                key to ""
            } else {
                key to when (value) {
                    is Value.String -> value.asString() ?: value.toString()
                    is Value.Boolean -> value.asBoolean()?.toString() ?: value.toString()
                    is Value.Integer -> value.asInteger()?.toString() ?: value.toString()
                    is Value.Double -> value.asDouble()?.toString() ?: value.toString()
                    else -> value.toString()
                }
            }
        }
        .toMap()

    return EvaluationContext(
        targetingKey = targetingKey,
        attributes = stringAttributes
    )
}

/**
 * Converts an OpenFeature context to the context of [_FlagsCoreInternalProxy], like the browser's evaluation context:
 * the targeting key under `targetingKey`, and the attributes with their JSON values. OpenFeature has no unset
 * targeting key, so an empty one stays empty, and a null context has an empty targeting key and no attributes.
 */
internal fun OpenFeatureEvaluationContext?.toCoreContext(): Map<String, Any?> {
    val context = LinkedHashMap<String, Any?>()
    this?.asMap()?.forEach { (key, value) -> context[key] = value.toJsonValue() }
    context[TARGETING_KEY_ATTRIBUTE] = this?.getTargetingKey().orEmpty()
    return context
}

// Like `JSON.stringify` in the browser, a date is its ISO 8601 text.
@OptIn(ExperimentalTime::class)
private fun Value.toJsonValue(): Any? = when (this) {
    is Value.String -> string
    is Value.Boolean -> boolean
    is Value.Integer -> integer
    is Value.Double -> double
    is Value.Instant -> instant.toString()
    is Value.Structure -> structure.mapValues { (_, member) -> member.toJsonValue() }
    is Value.List -> list.map { it.toJsonValue() }
    Value.Null -> null
}

/**
 * Converts a configuration error or a fetch failure to the OpenFeature error that the browser's `toOpenFeatureError`
 * picks: a parse error, an invalid context, or not ready. A fetch can also fail with another code, a general error.
 */
internal fun _FlagsCoreInternalProxy.Failure.toOpenFeatureError(): OpenFeatureError = when (errorCode) {
    ErrorCode.PARSE_ERROR -> OpenFeatureError.ParseError(errorMessage)
    ErrorCode.INVALID_CONTEXT -> OpenFeatureError.InvalidContextError(errorMessage)
    ErrorCode.PROVIDER_NOT_READY -> OpenFeatureError.ProviderNotReadyError(errorMessage)
    ErrorCode.FLAG_NOT_FOUND,
    ErrorCode.TYPE_MISMATCH,
    ErrorCode.GENERAL -> OpenFeatureError.GeneralError(errorMessage)
}

/**
 * Returns the OpenFeature error code with the name [code], as the core and the browser write it, or
 * [OpenFeatureErrorCode.GENERAL] for another name.
 */
internal fun openFeatureErrorCode(code: String): OpenFeatureErrorCode = when (code) {
    "PROVIDER_NOT_READY" -> OpenFeatureErrorCode.PROVIDER_NOT_READY
    "FLAG_NOT_FOUND" -> OpenFeatureErrorCode.FLAG_NOT_FOUND
    "PARSE_ERROR" -> OpenFeatureErrorCode.PARSE_ERROR
    "TYPE_MISMATCH" -> OpenFeatureErrorCode.TYPE_MISMATCH
    "TARGETING_KEY_MISSING" -> OpenFeatureErrorCode.TARGETING_KEY_MISSING
    "INVALID_CONTEXT" -> OpenFeatureErrorCode.INVALID_CONTEXT
    "PROVIDER_FATAL" -> OpenFeatureErrorCode.PROVIDER_FATAL
    else -> OpenFeatureErrorCode.GENERAL
}

/**
 * Converts a Datadog [ResolutionDetails] to an OpenFeature [ProviderEvaluation].
 */
internal fun <T : Any> ResolutionDetails<T>.toProviderEvaluation(): ProviderEvaluation<T> = ProviderEvaluation(
    value = this.value,
    variant = this.variant,
    reason = this.reason?.name,
    errorCode = this.errorCode?.toOpenFeatureErrorCode(),
    errorMessage = this.errorMessage,
    metadata = this.flagMetadata.toEvaluationMetadata()
)

internal fun Map<String, Any>.toEvaluationMetadata(): EvaluationMetadata {
    val builder = Builder()
    forEach { (key, value) ->
        when (value) {
            is String -> builder.putString(key, value)
            is Boolean -> builder.putBoolean(key, value)
            is Int -> builder.putInt(key, value)
            is Double -> builder.putDouble(key, value)
            else -> builder.putString(key, value.toString())
        }
    }
    return builder.build()
}

/**
 * Returns the `HOOK` features in [ResolutionDetails.flagMetadata], keyed by feature key.
 */
internal fun ResolutionDetails<*>.hookFeatures(): Map<String, Any> {
    if (flagMetadata.keys.none { it.startsWith(ExposureMetadata.FEATURE_PREFIX) }) return emptyMap()
    val features = mutableMapOf<String, Any>()
    flagMetadata.forEach { (key, value) ->
        if (key.startsWith(ExposureMetadata.FEATURE_PREFIX)) {
            features[key.removePrefix(ExposureMetadata.FEATURE_PREFIX)] = value
        }
    }
    return features
}

/**
 * Converts a Datadog [ErrorCode] to an OpenFeature [ErrorCode].
 */
internal fun ErrorCode.toOpenFeatureErrorCode(): OpenFeatureErrorCode = when (this) {
    ErrorCode.GENERAL ->
        OpenFeatureErrorCode.GENERAL

    ErrorCode.INVALID_CONTEXT ->
        OpenFeatureErrorCode.INVALID_CONTEXT

    ErrorCode.PROVIDER_NOT_READY ->
        OpenFeatureErrorCode.PROVIDER_NOT_READY

    ErrorCode.FLAG_NOT_FOUND ->
        OpenFeatureErrorCode.FLAG_NOT_FOUND

    ErrorCode.PARSE_ERROR ->
        OpenFeatureErrorCode.PARSE_ERROR

    ErrorCode.TYPE_MISMATCH ->
        OpenFeatureErrorCode.TYPE_MISMATCH
}

internal const val ASSIGNMENT_TOKEN_ATTRIBUTE: String = "dd_assignment_token"
private const val TARGETING_KEY_ATTRIBUTE = "targetingKey"
private const val EXPERIMENTATION_OPT_OUT_ATTRIBUTE = "dd_experimentation_opt_out_at"
private const val INVALID_ASSIGNMENT_TOKEN_SENTINEL = "\u0000"
