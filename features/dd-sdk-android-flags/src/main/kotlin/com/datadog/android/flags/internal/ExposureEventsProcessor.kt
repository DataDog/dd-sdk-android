/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import androidx.collection.LruCache
import com.datadog.android.api.feature.Feature.Companion.FLAGS_FEATURE_NAME
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.internal.model.ExposureEvent
import com.datadog.android.flags.internal.model.SplitFeatureDestinations
import com.datadog.android.flags.internal.model.forDestination
import com.datadog.android.flags.internal.storage.RecordWriter
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.flags.model.UnparsedFlagWithFeatures
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.privacy.TrackingConsent

/**
 * @param writer receives the exposure events to send.
 * @param timeProvider provides event timestamps.
 * @param sdkCore resolves the consent-aware write scope when an event is queued.
 * @param writeEvents false to record exposures in the cache without building or writing events.
 */
internal class ExposureEventsProcessor(
    private val writer: RecordWriter,
    private val timeProvider: TimeProvider,
    private val sdkCore: FeatureSdkCore,
    private val writeEvents: Boolean = true
) : EventsProcessor {

    private data class CacheKey(
        val targetingKey: String,
        val flagKey: String
    )

    private data class CacheValue(
        val allocationKey: String,
        val variationKey: String,
        val serialId: Long?
    )

    @Suppress("UnsafeThirdPartyFunctionCall") // maxSize > 0
    private val exposuresSentCache = LruCache<CacheKey, CacheValue>(MAX_CACHE_ENTRIES)

    private var trackingConsent: TrackingConsent? = null

    // A denied startup handoff stays invalid even if consent changes back before the context worker runs it.
    private var startupWritesValid = true

    override fun updateTrackingConsent(previousConsent: TrackingConsent?, newConsent: TrackingConsent) {
        synchronized(exposuresSentCache) {
            // A change notification can arrive before the initial context read.
            val leftDenial = (trackingConsent ?: previousConsent) == TrackingConsent.NOT_GRANTED &&
                newConsent != TrackingConsent.NOT_GRANTED
            if (newConsent == TrackingConsent.NOT_GRANTED || leftDenial) startupWritesValid = false
            if (leftDenial) exposuresSentCache.evictAll()
            trackingConsent = newConsent
        }
    }

    override fun isExposureRecorded(
        flagKey: String,
        context: EvaluationContext,
        allocationKey: String,
        variantKey: String,
        serialId: Long?
    ): Boolean = synchronized(exposuresSentCache) {
        exposuresSentCache[CacheKey(context.targetingKey, flagKey)] ==
            CacheValue(allocationKey, variantKey, serialId)
    }

    override fun admitExposure(
        flagKey: String,
        context: EvaluationContext,
        allocationKey: String,
        variantKey: String,
        serialId: Long?,
        features: Map<String, Any>
    ): Boolean {
        return synchronized(exposuresSentCache) {
            recordExposure(flagKey, context, allocationKey, variantKey, serialId, features)
        }
    }

    override fun processEvent(flagKey: String, context: EvaluationContext, data: UnparsedFlag): Boolean {
        val cacheKey = CacheKey(context.targetingKey, flagKey)
        val cacheValue = CacheValue(data.allocationKey, data.variationKey, data.serialId)
        return synchronized(exposuresSentCache) {
            if (exposuresSentCache[cacheKey] == cacheValue) return@synchronized true
            recordExposure(
                flagKey,
                context,
                data.allocationKey,
                data.variationKey,
                data.serialId,
                (data as? UnparsedFlagWithFeatures)?.features
                    ?.forDestination(SplitFeatureDestinations.DESTINATION_EXPOSURE)
                    .orEmpty()
            )
        }
    }

    private fun recordExposure(
        flagKey: String,
        context: EvaluationContext,
        allocationKey: String,
        variantKey: String,
        serialId: Long?,
        features: Map<String, Any>
    ): Boolean {
        if (writeEvents) {
            writeExposureEvent(buildExposureEvent(flagKey, context, allocationKey, variantKey, serialId, features))
        }
        @Suppress("UnsafeThirdPartyFunctionCall")
        exposuresSentCache.put(
            CacheKey(context.targetingKey, flagKey),
            CacheValue(allocationKey, variantKey, serialId)
        )
        return false
    }

    private fun buildExposureEvent(
        flagKey: String,
        context: EvaluationContext,
        allocationKey: String,
        variantKey: String,
        serialId: Long?,
        features: Map<String, Any>
    ): ExposureEvent {
        val now = timeProvider.getDeviceTimestampMillis()
        return ExposureEvent(
            timestamp = now,
            allocation = ExposureEvent.Identifier(allocationKey),
            flag = ExposureEvent.Identifier(flagKey),
            variant = ExposureEvent.Identifier(variantKey),
            subject = ExposureEvent.Subject(
                id = context.targetingKey,
                attributes = ExposureEvent.Attributes(
                    additionalProperties = context.attributes.toMutableMap()
                )
            ),
            serialId = serialId,
            features = features.takeIf { it.isNotEmpty() }
                ?.let { ExposureEvent.Features(it.toMutableMap<String, Any?>()) }
        )
    }

    private fun writeExposureEvent(record: ExposureEvent) {
        val provisional = trackingConsent == null
        sdkCore.getFeature(FLAGS_FEATURE_NAME)?.withWriteContext { _, writeScope ->
            if (!provisional || startupWritesValid) {
                writeScope { batchWriter -> writer.write(record, batchWriter) }
            }
        }
    }

    companion object {
        // Supports the expected high-water mark of two subjects evaluating
        // 2,500 flags each. Normal flag keys are typically tens of characters,
        // so entry count is easier to reason about than object-size estimates.
        private const val MAX_CACHE_ENTRIES = 5_000
    }
}
