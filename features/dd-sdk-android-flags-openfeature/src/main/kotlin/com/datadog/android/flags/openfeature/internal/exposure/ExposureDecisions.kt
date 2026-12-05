/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.exposure

import com.datadog.android.flags.internal.model.RoutedFeatureMaps
import com.datadog.android.flags.model.EvaluationContext
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.Reason
import java.util.WeakHashMap

/**
 * Exposure decisions of the evaluations that a provider resolved.
 *
 * OpenFeature passes the provider's metadata instance unchanged to every hook of the same evaluation, and the
 * provider makes that metadata unique, so it keys the evaluation's decision. A decision is released when
 * OpenFeature drops the evaluation result, so nested evaluations cannot evict it.
 */
internal class ExposureDecisions(
    // A decision lives as long as its evaluation's metadata is reachable, which spans all hooks of the evaluation.
    // It must not reference that metadata: the map would then never release the entry.
    private val decisions: MutableMap<EvaluationMetadata, Decision> = WeakHashMap()
) {

    /**
     * Carries only immutable root decision data that OpenFeature's non-iterable metadata API cannot reconstruct.
     * Emission and cache mutation belong exclusively to the provider final hook.
     */
    internal class Decision(
        features: RoutedFeatureMaps?,
        val context: EvaluationContext?,
        val isExposure: Boolean,
        val cacheHit: Boolean?
    ) {
        val routedFeatures: RoutedFeatureMaps? = features?.copy(
            publicHook = features.publicHook?.toMap(),
            exposureEvent = features.exposureEvent?.toMap(),
            evaluationEvent = features.evaluationEvent?.toMap()
        )
        val hookFeatures: Map<String, Any> = routedFeatures?.publicHook.orEmpty()
        private var effectiveCacheHit: Boolean? = cacheHit

        fun updateCacheHit(cacheHit: Boolean?) {
            effectiveCacheHit = cacheHit
        }

        /**
         * Returns the captured cache verdict without recording an exposure.
         * @return whether it was already recorded, or null for a non-exposure or a stale evaluation.
         */
        fun complete(): Boolean? = effectiveCacheHit.takeIf { isExposure }
    }

    fun register(
        metadata: EvaluationMetadata,
        features: RoutedFeatureMaps?,
        context: EvaluationContext?,
        isExposure: Boolean,
        cacheHit: Boolean?
    ) {
        val decision = Decision(features, context, isExposure, cacheHit)
        synchronized(decisions) { decisions[metadata] = decision }
    }

    fun find(details: FlagEvaluationDetails<*>): Decision? = synchronized(decisions) { decisions[details.metadata] }

    /**
     * Makes the final exposure decision of a successful evaluation.
     * @return whether the exposure was already recorded, or null when [details] is not a Datadog exposure.
     */
    fun complete(details: FlagEvaluationDetails<*>): Boolean? =
        if (details.errorCode != null || details.reason == Reason.ERROR.name) null else find(details)?.complete()
}
