/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.internal.aggregation.EvaluationPrivacy
import com.datadog.android.flags.internal.aggregation.EvaluationTargetingKey
import com.datadog.android.flags.internal.aggregation.EvaluationTargetingKeyCache
import com.datadog.android.flags.internal.model.DatadogEvaluationMetadata
import com.datadog.android.flags.internal.model.DatadogFlagEvaluationDetails
import com.datadog.android.flags.internal.model.ExtendedEvaluationDetails
import com.datadog.android.flags.internal.model.TelemetryDetailLevel
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.ResolutionReason

/** Lifecycle-neutral first-level telemetry dispatch shared by native evaluation and the OpenFeature final hook. */
internal class FlagTelemetryProcessor(
    private val evaluationsFeature: EvaluationsFeature?,
    private val rumEvaluationLogger: RumEvaluationLogger,
    private val exposureProcessor: EventsProcessor,
    private val flagsConfiguration: FlagsConfiguration,
    private val targetingKeyCache: EvaluationTargetingKeyCache,
    private val internalLogger: InternalLogger?
) {
    fun process(
        details: DatadogFlagEvaluationDetails<*>,
        context: EvaluationContext?,
        telemetryTargetingKey: String? = context?.targetingKey,
        preparedTargetingKey: EvaluationTargetingKey? = null,
        trustedErrorMessage: String? = null
    ): Boolean? = process(
        ExtendedEvaluationDetails(details),
        context,
        telemetryTargetingKey,
        preparedTargetingKey,
        trustedErrorMessage
    )

    fun process(
        details: ExtendedEvaluationDetails<*>,
        context: EvaluationContext?,
        telemetryTargetingKey: String? = context?.targetingKey,
        preparedTargetingKey: EvaluationTargetingKey? = null,
        trustedRootErrorMessage: String? = null
    ): Boolean? {
        val evaluations = details.parentEvaluations + details.root
        evaluations.forEach { evaluation ->
            safely(evaluation.flagKey, "evaluation") {
                emitEvaluation(
                    evaluation,
                    context,
                    telemetryTargetingKey,
                    preparedTargetingKey,
                    if (evaluation === details.root) trustedRootErrorMessage else evaluation.errorMessage
                )
            }
        }
        val rootSucceeded = details.root.errorCode == null &&
            details.root.reason != ResolutionReason.ERROR.name
        if (rootSucceeded) {
            details.parentEvaluations.forEach { parent ->
                safely(parent.flagKey, "RUM") { trackRum(parent) }
            }
        }
        safely(details.root.flagKey, "RUM") { trackRum(details.root) }

        if (rootSucceeded) {
            details.parentEvaluations.forEach { parent ->
                safely(parent.flagKey, "exposure") { emitExposure(parent, context) }
            }
        }
        var effectiveRootCacheHit: Boolean? = details.root.exposureCacheHit
        safely(details.root.flagKey, "exposure") {
            effectiveRootCacheHit = emitExposure(details.root, context)
        }
        return effectiveRootCacheHit
    }

    private fun emitEvaluation(
        details: DatadogFlagEvaluationDetails<*>,
        context: EvaluationContext?,
        telemetryTargetingKey: String?,
        preparedTargetingKey: EvaluationTargetingKey?,
        trustedErrorMessage: String?
    ) {
        val level = details.telemetryPolicy.evaluations
        if (!flagsConfiguration.trackEvaluations || level == TelemetryDetailLevel.NONE) return
        val successful = details.errorCode == null && details.reason != ResolutionReason.ERROR.name
        val hasSelectedVariant = successful && details.isPresentInAssignment && details.variant != null
        val observeFull = level == TelemetryDetailLevel.FULL
        val anonymous = level == TelemetryDetailLevel.ANONYMOUS
        evaluationsFeature?.processEvaluationAt(
            flagKey = details.flagKey,
            context = if (anonymous) null else context,
            variantKey = details.variant.takeIf { hasSelectedVariant },
            allocationKey = details.allocationKey.takeIf { hasSelectedVariant },
            errorCode = EvaluationPrivacy.errorCode(details.errorCode?.name, details.errorMessage),
            // Native evaluator errors are SDK-authored. OpenFeature hook errors may contain
            // arbitrary application data, so callers must explicitly supply the trusted message.
            errorMessage = trustedErrorMessage,
            observeFullEvaluationData = observeFull,
            telemetryTargetingKey = if (anonymous) null else telemetryTargetingKey,
            preparedTargetingKey = if (anonymous) {
                null
            } else {
                preparedTargetingKey ?: targetingKeyCache.get(telemetryTargetingKey, observeFull)
            },
            features = details.features?.evaluationEvent.orEmpty(),
            evaluatedAtMs = details.evaluatedAtMs
        )
    }

    private fun trackRum(details: DatadogFlagEvaluationDetails<*>) {
        val enabled = flagsConfiguration.rumIntegrationEnabled &&
            details.telemetryPolicy.evaluations != TelemetryDetailLevel.NONE &&
            rumEvaluationLogger !is NoOpRumEvaluationLogger
        val successful = details.errorCode == null && details.reason != ResolutionReason.ERROR.name
        val hasSelectedVariant = details.isPresentInAssignment && details.variant != null
        if (enabled && successful && hasSelectedVariant) {
            details.value?.toPlainJsonValue()?.let { normalizedValue ->
                rumEvaluationLogger.logEvaluation(details.flagKey, normalizedValue)
            }
        }
    }

    private fun emitExposure(details: DatadogFlagEvaluationDetails<*>, context: EvaluationContext?): Boolean? {
        return when {
            !details.isExposure() || context == null -> null
            details.exposureCacheHit == true -> true
            !details.shouldSendExposure() -> null
            else -> {
                val allocationKey = details.allocationKey
                val variant = details.variant
                if (allocationKey == null || variant == null) {
                    null
                } else {
                    exposureProcessor.admitExposure(
                        flagKey = details.flagKey,
                        context = context,
                        allocationKey = allocationKey,
                        variantKey = variant,
                        serialId = DatadogEvaluationMetadata.readSerialId(details.serialId)?.toLong(),
                        features = details.features?.exposureEvent.orEmpty()
                    )
                }
            }
        }
    }

    private inline fun safely(flagKey: String, channel: String, block: () -> Unit) {
        try {
            block()
        } catch (@Suppress("TooGenericExceptionCaught") exception: Exception) {
            internalLogger?.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.TELEMETRY,
                { "Failed to record $channel flag telemetry for '$flagKey'." },
                exception
            )
        }
    }
}

internal fun DatadogFlagEvaluationDetails<*>.isExposure(): Boolean =
    errorCode == null && reason != ResolutionReason.ERROR.name && isPresentInAssignment && doLog &&
        !variant.isNullOrBlank() && !allocationKey.isNullOrBlank()

internal fun DatadogFlagEvaluationDetails<*>.shouldSendExposure(): Boolean =
    isExposure() && telemetryPolicy.exposures == TelemetryDetailLevel.FULL && exposureCacheHit == false
