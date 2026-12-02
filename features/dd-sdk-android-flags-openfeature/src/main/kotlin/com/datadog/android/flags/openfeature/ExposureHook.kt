/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags._FlagsInternalProxy
import com.datadog.android.flags.openfeature.internal.exposure.DatadogProviderMetadata
import com.datadog.android.flags.openfeature.internal.exposure.toDatadogDetails
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.Hook
import dev.openfeature.kotlin.sdk.HookContext
import dev.openfeature.kotlin.sdk.ImmutableContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * An OpenFeature hook that passes each completed flag evaluation, with its Datadog exposure decision,
 * to [callback], so that an application can record exposures in its own data store.
 *
 * Register it with `OpenFeatureAPI.addHooks(listOf(ExposureHook { evaluation -> ... }))`, or on a client.
 * Use [ExposureEvaluation.shouldSend] to keep new or changed exposures. The SDK sends these exposures to Datadog
 * when [com.datadog.android.flags.FlagsConfiguration.Builder.trackExposures] is on.
 *
 * The callback runs in the final hook stage, so it sees errors from `before` and `after` hooks. The provider
 * records the exposure in the final hook stage, after the provider and every `before` and `after` hook succeed.
 * Provider hooks run first in the final stage. If a later `finallyAfter` hook throws, the exposure stays recorded,
 * OpenFeature rethrows the exception, and it skips the `finallyAfter` hooks after the failing one, which can
 * include this hook.
 * The callback runs for evaluations of a [DatadogFlagsProvider], set as the OpenFeature provider or wrapped by a
 * provider that returns its `metadata`. A wrapping provider also returns the Datadog provider's `hooks`, which
 * record every exposure; a wrapper that drops them records an exposure when this callback runs. Composed
 * providers such as `MultiProvider` skip provider hooks, so the SDK records no exposures under them.
 *
 * An exception from the callback does not affect the evaluation. The first one is logged as a warning,
 * later ones at debug level. An `Error` from the callback reaches the caller of the evaluation, with the exposure
 * already recorded.
 *
 * @param callback receives each evaluation, on the evaluating thread. It must not do I/O.
 * @param internalLogger logs evaluations that come from a provider other than [DatadogFlagsProvider].
 */
class ExposureHook internal constructor(
    private val callback: ExposureCallback,
    private val internalLogger: InternalLogger
) : Hook<Any> {

    constructor(callback: ExposureCallback) : this(callback, InternalLogger.UNBOUND)

    private val callbackFailed = AtomicBoolean(false)
    private val warnedUnsupportedProvider = AtomicBoolean(false)

    override fun finallyAfter(ctx: HookContext<Any>, details: FlagEvaluationDetails<Any>, hints: Map<String, Any>) {
        val providerMetadata = ctx.providerMetadata as? DatadogProviderMetadata
        if (providerMetadata == null) {
            if (!warnedUnsupportedProvider.getAndSet(true)) {
                log(internalLogger, InternalLogger.Level.WARN) { UNSUPPORTED_PROVIDER_MESSAGE }
            }
            return
        }
        createEvaluations(ctx, details, providerMetadata).forEach { evaluation ->
            @Suppress("TooGenericExceptionCaught") // The callback is application code; an Error propagates.
            try {
                callback.onEvaluation(evaluation)
            } catch (e: Exception) {
                val level = if (callbackFailed.getAndSet(true)) {
                    InternalLogger.Level.DEBUG
                } else {
                    InternalLogger.Level.WARN
                }
                log(providerMetadata.internalLogger, level, e) { CALLBACK_FAILED_MESSAGE }
            }
        }
    }

    private fun createEvaluations(
        hookContext: HookContext<Any>,
        details: FlagEvaluationDetails<Any>,
        providerMetadata: DatadogProviderMetadata
    ): List<ExposureEvaluation> {
        val extended = providerMetadata.internalProxy.rehydrateEvaluationDetails(
            details.toDatadogDetails(hookContext.type)
        )
        val rootSucceeded = extended.root.errorCode == null && extended.root.reason != "ERROR"
        return (extended.parentEvaluations + extended.root).map { record ->
            createEvaluation(record, rootSucceeded, providerMetadata.exposureTrackingEnabled, hookContext)
        }
    }

    private fun createEvaluation(
        record: _FlagsInternalProxy.DatadogEvaluationDetails,
        rootSucceeded: Boolean,
        exposureTrackingEnabled: Boolean,
        hookContext: HookContext<Any>
    ): ExposureEvaluation {
        val isExposure = exposureTrackingEnabled && rootSucceeded && record.errorCode == null &&
            record.isPresentInAssignment && record.doLog &&
            !record.variant.isNullOrBlank() && !record.allocationKey.isNullOrBlank()
        val openFeatureContext = hookContext.ctx
        val context = openFeatureContext?.let {
            ImmutableContext(
                it.getTargetingKey(),
                it.asMap().filterKeys { key -> key != ASSIGNMENT_TOKEN_ATTRIBUTE }
            )
        }
        return ExposureEvaluation(
            flagKey = record.flagKey,
            variant = record.variant,
            allocationKey = record.allocationKey,
            targetingKey = openFeatureContext?.getTargetingKey()?.takeIf { it.isNotEmpty() },
            evaluationContext = context,
            features = record.features.publicHook,
            isExposure = isExposure,
            cacheHit = record.exposureCacheHit.takeIf { isExposure }
        )
    }

    private fun log(
        logger: InternalLogger,
        level: InternalLogger.Level,
        throwable: Throwable? = null,
        message: () -> String
    ) {
        logger.log(level, InternalLogger.Target.USER, message, throwable)
    }

    private companion object {
        private const val ASSIGNMENT_TOKEN_ATTRIBUTE = "dd_assignment_token"
        private const val CALLBACK_FAILED_MESSAGE =
            "Exposure callback failed; later failures are logged at debug level."
        private const val UNSUPPORTED_PROVIDER_MESSAGE =
            "ExposureHook only reports evaluations of a DatadogFlagsProvider set directly as the OpenFeature " +
                "provider. Other evaluations are ignored."
    }
}
