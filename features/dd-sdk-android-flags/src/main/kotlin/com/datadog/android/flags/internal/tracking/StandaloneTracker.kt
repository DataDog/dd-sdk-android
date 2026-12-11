/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.internal.DefaultRumEvaluationLogger
import com.datadog.android.flags.internal.EvaluationsFeature
import com.datadog.android.flags.internal.aggregation.EvaluationPrivacy
import com.datadog.android.flags.internal.buildExposureEvent
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.model.forDestination
import com.datadog.android.flags.internal.storage.RecordWriter
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.privacy.TrackingConsent

/**
 * Sends the flag events of evaluations that no [com.datadog.android.flags.FlagsClient] made, such as the evaluations
 * of a configuration that the application provides. Each call takes the evaluation context and the evaluation time,
 * so events are never dropped because another context is current.
 *
 * Exposures follow the browser SDK's repeat rule (see [ExposureCache]), not the client's rule. The switches of the
 * [FlagsConfiguration] apply: with exposure tracking off, exposures are recorded but not sent.
 *
 * Every context loses its assignment token before it is used, as in the browser SDK.
 *
 * Thread safety: all methods are thread-safe.
 */
internal class StandaloneTracker(
    private val sdkCore: FeatureSdkCore,
    private val flagsConfiguration: FlagsConfiguration,
    private val writer: RecordWriter,
    private val exposureCache: ExposureCache
) {

    /** @see ExposureCache.waitForLoad */
    fun waitForExposureCache(timeoutMs: Long): Boolean = exposureCache.waitForLoad(timeoutMs)

    /** Writes the recorded exposures at once, when the Flags feature stops. See [ExposureCache.stop]. */
    fun stop() = exposureCache.stop()

    /** @see ExposureCache.onConsentUpdated */
    fun onConsentUpdated(previousConsent: TrackingConsent, newConsent: TrackingConsent) =
        exposureCache.onConsentUpdated(previousConsent, newConsent)

    /** @see ExposureCache.clearAllData */
    fun clearAllData() = exposureCache.clearAllData()

    /**
     * @return true when this exposure repeats a recorded one, false when it is new, or null when [flag] is not an
     * exposure. It records nothing and sends nothing.
     */
    fun isExposureRecorded(
        flagKey: String,
        flag: UnparsedFlag,
        context: EvaluationContext,
        configurationId: String?
    ): Boolean? = if (isExposure(flag)) {
        val subject = AssignmentAuthorization.withoutCredential(context)
        exposureCache.contains(ExposureCacheEntry.create(flagKey, flag, subject, configurationId))
    } else {
        null
    }

    /**
     * Records the exposure of [flag], the successful evaluation of [flagKey] for [context] in the configuration
     * [configurationId]. A new exposure is sent when exposure tracking is on, at the evaluation time
     * [evaluationTimestampMs], in milliseconds since the epoch.
     *
     * @return true when this exposure repeats a recorded one, false when it is new, or null when [flag] is not an
     * exposure.
     */
    fun recordExposure(
        flagKey: String,
        flag: UnparsedFlag,
        context: EvaluationContext,
        configurationId: String?,
        evaluationTimestampMs: Long
    ): Boolean? {
        if (!isExposure(flag)) return null
        val subject = AssignmentAuthorization.withoutCredential(context)
        val isRepeat = exposureCache.record(ExposureCacheEntry.create(flagKey, flag, subject, configurationId))
        if (!isRepeat && flagsConfiguration.trackExposures) {
            writer.write(buildExposureEvent(flagKey, subject, flag, evaluationTimestampMs))
        }
        return isRepeat
    }

    /**
     * Records the evaluation of [flagKey] for [context] when evaluation tracking is on, at the evaluation time
     * [evaluationTimestampMs], in milliseconds since the epoch. [flag] is the evaluated assignment, or null when the
     * evaluation returned the default value. [errorCode] is the OpenFeature error code, or null on success: only
     * standard codes are sent, and any other code is sent as `GENERAL`. [observeFullEvaluationData] tells whether the
     * evaluated configuration consents to full evaluation data.
     */
    fun trackEvaluationEvent(
        flagKey: String,
        flag: UnparsedFlag?,
        context: EvaluationContext,
        errorCode: String?,
        observeFullEvaluationData: Boolean,
        evaluationTimestampMs: Long
    ) {
        if (!flagsConfiguration.trackEvaluations) return
        val evaluationsFeature = sdkCore.getFeature(Feature.FLAGS_EVALUATIONS_FEATURE_NAME)
            ?.unwrap<EvaluationsFeature>() ?: return
        val sanitizedErrorCode = EvaluationPrivacy.errorCode(errorCode, null)
        val assignment = flag.takeIf { sanitizedErrorCode == null }
        evaluationsFeature.processEvaluationAt(
            evaluationTimestampMs = evaluationTimestampMs,
            flagKey = flagKey,
            context = AssignmentAuthorization.withoutCredential(context),
            variantKey = assignment?.variationKey,
            allocationKey = assignment?.allocationKey,
            errorCode = sanitizedErrorCode,
            observeFullEvaluationData = observeFullEvaluationData,
            features = (assignment as? PrecomputedFlag)?.features
                ?.forDestination(SplitFeature.DESTINATION_EVALUATION)
                .orEmpty()
        )
    }

    /** Adds the flag to the active RUM view when the RUM integration is on and [variantKey] is not blank. */
    fun trackRumEvaluation(flagKey: String, variantKey: String) {
        if (!flagsConfiguration.rumIntegrationEnabled || variantKey.isBlank()) return
        val rumFeature = sdkCore.getFeature(Feature.RUM_FEATURE_NAME) ?: return
        DefaultRumEvaluationLogger(rumFeature).logEvaluation(flagKey, variantKey)
    }

    // Like the client and the browser SDK, an exposure needs an allocation and a variant that logs exposures.
    private fun isExposure(flag: UnparsedFlag): Boolean =
        flag.doLog && flag.allocationKey.isNotBlank() && flag.variationKey.isNotBlank()
}
