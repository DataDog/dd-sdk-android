/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import androidx.collection.LruCache
import com.datadog.android.api.feature.EventWriteSubmission
import com.datadog.android.api.feature.FeatureScopeWithSubmissionResult
import com.datadog.android.flags._FlagsInternalProxy.SnapshotExposureDecision
import com.datadog.android.flags.internal.model.ExposureEvent
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.model.forDestination
import com.datadog.android.flags.internal.storage.RecordWriter
import com.datadog.android.flags.internal.storage.writeExposure
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.flags.model.UnparsedFlagWithFeatures
import com.datadog.android.internal.time.TimeProvider

/**
 * @param writer receives the exposure events to send.
 * @param timeProvider provides event timestamps.
 * @param writeEvents false to record exposures in the cache without building or writing events.
 * @param admissions owns pending snapshot decisions for this feature generation.
 */
internal class ExposureEventsProcessor(
    private val writer: RecordWriter,
    private val timeProvider: TimeProvider,
    private val writeEvents: Boolean = true,
    private val admissions: SnapshotAdmissionQueue? = null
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

    override fun processEvent(flagKey: String, context: EvaluationContext, data: UnparsedFlag): Boolean {
        val assignment = data.toCacheValue()
        return record(CacheKey(context.targetingKey, flagKey), assignment) {
            if (writeEvents) writer.write(buildExposureEvent(flagKey, context, assignment, data.exposureFeatures()))
            true
        } == SnapshotExposureDecision.DUPLICATE
    }

    override fun close() {
        admissions?.close()
    }

    fun submitSnapshot(
        flagsFeatureScope: FeatureScopeWithSubmissionResult,
        key: String,
        flag: UnparsedFlag,
        context: EvaluationContext,
        sendToDatadog: Boolean,
        onDecision: (SnapshotExposureDecision) -> Unit,
        ifAuthorized: (() -> SnapshotExposureDecision) -> SnapshotExposureDecision
    ) {
        if (admissions == null) {
            onDecision(SnapshotExposureDecision.UNAVAILABLE)
            return
        }
        val record = captureExposure(key, context, flag)
        admissions.submit(flagsFeatureScope, sendToDatadog && writeEvents, onDecision) { writer ->
            ifAuthorized { record(writer) }
        }
    }

    private fun captureExposure(
        flagKey: String,
        context: EvaluationContext,
        data: UnparsedFlag
    ): (EventWriteSubmission?) -> SnapshotExposureDecision {
        val key = CacheKey(context.targetingKey, flagKey)
        val assignment = data.toCacheValue()
        val features = data.exposureFeatures()
        return { writer ->
            record(key, assignment) {
                if (writer == null) {
                    true
                } else {
                    val event = buildExposureEvent(flagKey, context, assignment, features)
                    writer.submit { it.writeExposure(event) }
                }
            }
        }
    }

    private inline fun record(
        key: CacheKey,
        assignment: CacheValue,
        submit: () -> Boolean
    ): SnapshotExposureDecision = synchronized(exposuresSentCache) {
        when {
            exposuresSentCache[key] == assignment -> SnapshotExposureDecision.DUPLICATE
            !submit() -> SnapshotExposureDecision.UNAVAILABLE
            else -> {
                @Suppress("UnsafeThirdPartyFunctionCall") // safe - non-null key and value
                exposuresSentCache.put(key, assignment)
                SnapshotExposureDecision.ADMITTED
            }
        }
    }

    private fun UnparsedFlag.toCacheValue() = CacheValue(
        allocationKey = allocationKey,
        variationKey = variationKey,
        serialId = serialId
    )

    private fun UnparsedFlag.exposureFeatures() =
        (this as? UnparsedFlagWithFeatures)?.features?.forDestination(SplitFeature.DESTINATION_EXPOSURE).orEmpty()

    private fun buildExposureEvent(
        flagKey: String,
        context: EvaluationContext,
        data: CacheValue,
        features: Map<String, Any>
    ): ExposureEvent {
        val now = timeProvider.getDeviceTimestampMillis()
        return ExposureEvent(
            timestamp = now,
            allocation = ExposureEvent.Identifier(data.allocationKey),
            flag = ExposureEvent.Identifier(flagKey),
            variant = ExposureEvent.Identifier(data.variationKey),
            subject = ExposureEvent.Subject(
                id = context.targetingKey,
                attributes = ExposureEvent.Attributes(
                    additionalProperties = context.attributes.toMutableMap()
                )
            ),
            serialId = data.serialId,
            features = features.takeIf { it.isNotEmpty() }?.let { ExposureEvent.Features(it.toMutableMap()) }
        )
    }

    companion object {
        // Supports the expected high-water mark of two subjects evaluating
        // 2,500 flags each. Normal flag keys are typically tens of characters,
        // so entry count is easier to reason about than object-size estimates.
        private const val MAX_CACHE_ENTRIES = 5_000
    }
}
