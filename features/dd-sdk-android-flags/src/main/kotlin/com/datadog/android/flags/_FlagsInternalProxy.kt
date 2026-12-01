/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.internal.DatadogFlagsClient
import com.datadog.android.flags.internal.NoOpFlagsClient
import com.datadog.android.flags.internal.evaluation.EvaluationContextOutcomeCallback
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import com.datadog.android.flags.model.ResolutionDetails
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
 */
@InternalApi
@Suppress("ClassName", "ClassNaming", "UndocumentedPublicFunction", "TooManyFunctions")
class _FlagsInternalProxy(private val client: FlagsClient) {
    /**
     * Returns the logger of the SDK core that the client was created for. A [FlagsClient] that the application
     * implements gets [InternalLogger.UNBOUND].
     */
    fun getInternalLogger(): InternalLogger = when (client) {
        is DatadogFlagsClient -> client.featureSdkCore.internalLogger
        is NoOpFlagsClient -> client.sdkCore.internalLogger
        else -> InternalLogger.UNBOUND
    }

    /** Outcome of recording the supplied assignment in the native exposure cache. */
    enum class SnapshotExposureDecision {
        /** The cache recorded a new or changed assignment, including in record-only mode. */
        ADMITTED,

        /** The cache already held this assignment for the subject and flag. */
        DUPLICATE,

        /** The successful evaluation lacked the identity or assignment required for an exposure. */
        INELIGIBLE,

        /** No native verdict was available under the current client or consent policy. */
        UNAVAILABLE
    }

    /**
     * Records a successful evaluation of the supplied assignment. Pass null for a missing subject;
     * an explicitly empty targeting key is a subject. Record-only calls share the delivery cache.
     * Completion runs once, possibly inline for an ineligible or unavailable client.
     * When sending, ADMITTED acknowledges an accepted I/O handoff; rejection leaves the cached assignment unchanged.
     */
    fun admitSnapshotExposure(
        flagKey: String,
        flag: UnparsedFlag,
        context: EvaluationContext?,
        sendToDatadog: Boolean,
        onDecision: (SnapshotExposureDecision) -> Unit
    ) {
        val hasAssignment = flag.doLog && flag.allocationKey.isNotBlank() && flag.variationKey.isNotBlank()
        val complete: (SnapshotExposureDecision) -> Unit = { decision ->
            try {
                onDecision(decision)
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                getInternalLogger().log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.MAINTAINER,
                    { "Snapshot exposure completion failed." },
                    e
                )
            }
        }
        when {
            client !is DatadogFlagsClient -> complete(SnapshotExposureDecision.UNAVAILABLE)
            context == null || !hasAssignment -> complete(SnapshotExposureDecision.INELIGIBLE)
            else -> client.recordSnapshotExposure(flagKey, flag, context, sendToDatadog, complete)
        }
    }

    fun isExperimentationOptOutEnabled(): Boolean =
        (client as? DatadogFlagsClient)?.experimentationOptOut?.enabled == true

    fun setEvaluationContextWithOutcome(
        context: EvaluationContext,
        telemetryOptedOut: Boolean?,
        completion: (FlagsClientState, Throwable?) -> Unit
    ) {
        val callback = object : EvaluationContextOutcomeCallback {
            override fun onSuccess(state: FlagsClientState) = completion(state, null)

            override fun onFailure(error: Throwable, state: FlagsClientState) = completion(state, error)

            override fun onSuccess() = completion(client.state.getCurrentState(), null)

            override fun onFailure(error: Throwable) = completion(client.state.getCurrentState(), error)
        }
        if (client is DatadogFlagsClient) {
            client.setEvaluationContext(context, callback, telemetryOptedOut)
        } else {
            client.setEvaluationContext(context, callback)
        }
    }

    fun isEvaluationTelemetryOptOutParameterEnabled(): Boolean =
        (client as? DatadogFlagsClient)?.evaluationTelemetryOptOutParameterEnabled == true

    /**
     * Returns the installed assignments only if they were fetched for [context] and, with an enabled
     * experimentation opt-out mode, [context] is still the current request. Returns null otherwise,
     * including for a client that is not a Datadog client.
     * Use it in a completion callback: a newer request can install before the callback runs.
     */
    fun getFlagAssignmentsSnapshot(context: EvaluationContext): Map<String, UnparsedFlag>? =
        (client as? DatadogFlagsClient)?.getFlagAssignmentsSnapshot(context)

    fun getFlagAssignmentsSnapshot(): Map<String, UnparsedFlag> = if (client is DatadogFlagsClient) {
        client.getFlagAssignmentsSnapshot()
    } else {
        emptyMap()
    }

    /**
     * Records exposure, evaluation, and RUM tracking according to the enabled native features.
     * Use the separate operations below for independently selected tracking hooks.
     */
    fun trackFlagSnapshotEvaluation(flagKey: String, flag: UnparsedFlag, context: EvaluationContext) {
        trackFlagSnapshotEvaluation(flagKey, flag, context, context.targetingKey)
    }

    /**
     * Replays an evaluation with a separate identity for evaluation telemetry.
     *
     * [telemetryTargetingKey] is omitted when null and preserved when empty. Non-empty values follow
     * the snapshot's telemetry consent. [context] still identifies the subject for exposures and opt-out.
     */
    fun trackFlagSnapshotEvaluation(
        flagKey: String,
        flag: UnparsedFlag,
        context: EvaluationContext,
        telemetryTargetingKey: String?
    ) {
        if (client is DatadogFlagsClient) {
            client.trackFlagSnapshotEvaluation(flagKey, flag, context, telemetryTargetingKey)
        }
    }

    /**
     * Records only an exposure, using the flag and context captured by the caller, without fetching configuration.
     * Evaluation telemetry opt-out intentionally does not suppress exposures.
     */
    fun trackFlagExposure(flagKey: String, flag: UnparsedFlag, context: EvaluationContext) {
        if (client is DatadogFlagsClient) {
            client.trackFlagExposure(flagKey, flag, context)
        }
    }

    /**
     * Records only an evaluation event, without fetching configuration or reporting to RUM.
     * Respects the client's evaluation telemetry opt-out settings.
     * A missing flag represents a runtime default. Unknown OpenFeature error codes are reported as `GENERAL`.
     * The sanitized code is sent as the event's error message, matching the iOS bridge.
     */
    fun trackFlagEvaluationEvent(
        flagKey: String,
        flag: UnparsedFlag?,
        context: EvaluationContext,
        errorCode: String?
    ) {
        if (client is DatadogFlagsClient) {
            client.trackFlagEvaluationEvent(flagKey, flag, context, errorCode)
        }
    }

    /**
     * Records an evaluation with the consent and telemetry identity captured by the bridge.
     * This also preserves consent for errors without an assignment. Null identities are omitted;
     * empty identities remain empty. [context] continues to identify the subject for opt-out.
     */
    fun trackFlagEvaluationEvent(
        flagKey: String,
        flag: UnparsedFlag?,
        context: EvaluationContext,
        errorCode: String?,
        observeFullEvaluationData: Boolean,
        telemetryTargetingKey: String?
    ) {
        if (client is DatadogFlagsClient) {
            client.trackFlagEvaluationEvent(
                flagKey,
                flag,
                context,
                errorCode,
                observeFullEvaluationData,
                telemetryTargetingKey
            )
        }
    }

    /**
     * Records only a RUM flag annotation, respecting the client's evaluation telemetry opt-out settings.
     * Does not fetch configuration, record an exposure, or record an evaluation event.
     */
    fun trackFlagRumEvaluation(flagKey: String, variantKey: String, context: EvaluationContext) {
        if (client is DatadogFlagsClient) {
            client.trackFlagRumEvaluation(flagKey, variantKey, context)
        }
    }

    /**
     * Resolves like [FlagsClient.resolve], but does not record the exposure. The caller invokes
     * [DeferredExposureResolution.recordExposure] once, after the evaluation has succeeded.
     * A client that is not a Datadog client resolves normally and returns no exposure.
     */
    fun <T : Any> resolveDeferringExposure(flagKey: String, defaultValue: T): DeferredExposureResolution<T> =
        if (client is DatadogFlagsClient) {
            client.resolveDeferringExposure(flagKey, defaultValue)
        } else {
            DeferredExposureResolution(client.resolve(flagKey, defaultValue), null, null)
        }

    /**
     * A resolution whose exposure is not recorded yet.
     *
     * @param T the type of the flag value.
     * @property details the resolution.
     * @property context the evaluation context of the assignments that were read, or null when none were read.
     * @property recordExposure records the exposure, sends it when exposure tracking is on, and returns whether
     * it was already recorded. It returns null when a newer evaluation context has replaced the evaluated one.
     * The property is null for a non-exposure.
     */
    class DeferredExposureResolution<T : Any>(
        val details: ResolutionDetails<T>,
        val context: EvaluationContext?,
        val recordExposure: (() -> Boolean?)?
    )
}
