/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.internal.FlagsFeature
import com.datadog.android.flags.internal.tracking.StandaloneTracker
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.lint.InternalApi

/**
 * This class exposes internal methods that are used by other Datadog modules and cross-platform
 * frameworks. It is not meant for public use.
 *
 * DO NOT USE this class or its methods if you are not working on the internals of the Datadog SDK
 * or one of the cross-platform frameworks.
 *
 * Methods, members, and functionality of this class are subject to change without notice, as they
 * are not considered part of the public interface of the Datadog SDK.
 *
 * It sends the flag events of evaluations that no [FlagsClient] made, through the Flags feature of [sdkCore]. The
 * exposure and evaluation calls take the evaluation context and the evaluation time, so an event is never dropped
 * because another context is current. Take the evaluation time from the device clock of the SDK, as the client does:
 * `FeatureSdkCore.timeProvider.getDeviceTimestampMillis()`.
 *
 * Exposures follow the browser SDK's repeat rule, which the client does not use: an exposure is sent again when the
 * subject's attributes, the assignment or the configuration change. The recorded exposures persist across restarts.
 * Every method does nothing, or returns null or false, while the Flags feature of [sdkCore] is not enabled.
 *
 * @param sdkCore the SDK instance whose Flags feature sends the events.
 */
@InternalApi
@Suppress("ClassName", "ClassNaming")
class _FlagsTrackingInternalProxy(private val sdkCore: SdkCore) {

    private val tracker: StandaloneTracker?
        get() = (sdkCore as? FeatureSdkCore)
            ?.getFeature(Feature.FLAGS_FEATURE_NAME)
            ?.unwrap<FlagsFeature>()
            ?.standaloneTracker

    /**
     * Loads the recorded exposures and waits until they are loaded, or until [timeoutMs] passes.
     * Call it before the first evaluation, from a background thread, so that exposures recorded before a restart
     * are repeats. The other methods never wait: before the load completes, they use the exposures recorded since.
     *
     * @param timeoutMs the longest wait, in milliseconds.
     * @return true when the recorded exposures are loaded.
     */
    fun waitForExposureCache(timeoutMs: Long): Boolean = tracker?.waitForExposureCache(timeoutMs) ?: false

    /**
     * Checks whether an exposure repeats a recorded one, without recording or sending it.
     * The arguments are the same as for [recordExposure].
     *
     * @return true for a repeat, false for a new exposure, or null when [flag] is not an exposure or Flags is not
     * enabled.
     */
    fun isExposureRecorded(
        flagKey: String,
        flag: UnparsedFlag,
        context: EvaluationContext,
        configurationId: String?
    ): Boolean? = tracker?.isExposureRecorded(flagKey, flag, context, configurationId)

    /**
     * Records the exposure of a successful evaluation, and sends it when it is new and exposure tracking is on.
     * With exposure tracking off, it records the exposure without sending it, so the result stays the same.
     *
     * @param flagKey the evaluated flag.
     * @param flag the evaluated assignment. It is an exposure when it logs exposures and has an allocation and a
     * variant.
     * @param context the evaluation context. Its `dd_assignment_token` attribute is removed.
     * @param configurationId identifies the evaluated configuration, or null when unknown. After a change of id, the
     * next exposure of each flag is new. Give the id of the browser SDK's `DatadogCoreProvider`: the MD5 hash of the
     * configuration string without `fetchedAt` and `etag`, and without the `createdAt` of the rules response.
     * @param evaluationTimestampMs the evaluation time, in milliseconds since the epoch, sent as the event time.
     * @return true for a repeat, false for a new exposure, or null when [flag] is not an exposure or Flags is not
     * enabled.
     */
    fun recordExposure(
        flagKey: String,
        flag: UnparsedFlag,
        context: EvaluationContext,
        configurationId: String?,
        evaluationTimestampMs: Long
    ): Boolean? = tracker?.recordExposure(flagKey, flag, context, configurationId, evaluationTimestampMs)

    /**
     * Records a flag evaluation event, when evaluation tracking is on. Call it for every evaluation, including
     * errors. A code that is not a standard OpenFeature error code is sent as `GENERAL`.
     *
     * @param flagKey the evaluated flag.
     * @param flag the evaluated assignment, or null when the evaluation returned the default value.
     * @param context the evaluation context. Its `dd_assignment_token` attribute is removed.
     * @param errorCode the OpenFeature error code, or null when the evaluation succeeded.
     * @param observeFullEvaluationData whether the evaluated configuration consents to full evaluation data. Without
     * consent, the targeting key is sent as a hash.
     * @param evaluationTimestampMs the evaluation time, in milliseconds since the epoch.
     */
    fun trackEvaluationEvent(
        flagKey: String,
        flag: UnparsedFlag?,
        context: EvaluationContext,
        errorCode: String?,
        observeFullEvaluationData: Boolean,
        evaluationTimestampMs: Long
    ) {
        tracker?.trackEvaluationEvent(
            flagKey,
            flag,
            context,
            errorCode,
            observeFullEvaluationData,
            evaluationTimestampMs
        )
    }

    /**
     * Adds a successful flag evaluation to the active RUM view, when the RUM integration is on and RUM is enabled.
     *
     * @param flagKey the evaluated flag.
     * @param variantKey the selected variant. Nothing is added when it is blank.
     */
    fun trackRumEvaluation(flagKey: String, variantKey: String) {
        tracker?.trackRumEvaluation(flagKey, variantKey)
    }
}
