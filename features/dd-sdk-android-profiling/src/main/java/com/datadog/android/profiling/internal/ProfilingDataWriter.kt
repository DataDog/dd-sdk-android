/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.profiling.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.core.metrics.MethodCallSamplingRate
import com.datadog.android.internal.profiling.ProfilerEvent
import com.datadog.android.internal.profiling.ProfilingRumContext
import com.datadog.android.internal.utils.formatIsoUtc
import com.datadog.android.profiling.internal.domain.ProfilingBatchMetadata
import com.datadog.android.profiling.internal.perfetto.PerfettoResult
import com.datadog.android.profiling.internal.perfetto.ProfileType
import com.datadog.android.profiling.internal.telemetry.ProfilingTelemetry
import com.datadog.android.profiling.internal.utils.CompressionResult
import com.datadog.android.profiling.internal.utils.bootNtpOffsetNs
import com.datadog.android.profiling.internal.utils.compressFileSafe
import com.datadog.android.profiling.internal.utils.fileDeleteSafe
import com.datadog.android.profiling.model.ProfileEvent
import com.datadog.android.profiling.model.RumMetadataEvent
import com.google.gson.JsonArray
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

@Suppress("TooManyFunctions")
internal class ProfilingDataWriter(
    private val sdkCore: FeatureSdkCore,
    private val compressFile: (File) -> CompressionResult = {
        compressFileSafe(it, MAX_PROFILE_SIZE_BYTES, sdkCore.internalLogger)
    }
) : ProfilingWriter {

    override fun writeManualProfile(
        profilingResult: PerfettoResult,
        longTasks: List<ProfilerEvent.RumLongTaskEvent>,
        anrEvents: List<ProfilerEvent.RumAnrEvent>,
        vitalEvents: List<ProfilerEvent.RumVitalEvent>
    ) {
        writeBatchEvent(profilingResult.resultFilePath) { context ->
            buildRawBatchEvent(
                context = context,
                profilingResult = profilingResult,
                longTaskEvents = longTasks,
                anrEvents = anrEvents,
                vitalEvents = vitalEvents
            )
        }
    }

    override fun writeHeapProfile(
        profilingResult: PerfettoResult,
        memoryWarningEvents: List<ProfilerEvent.RumMemoryWarningEvent>
    ) {
        writeBatchEvent(profilingResult.resultFilePath) { context ->
            buildHeapRawBatchEvent(
                context = context,
                profilingResult = profilingResult,
                memoryWarningEvents = memoryWarningEvents
            )
        }
    }

    override fun writeTriggerProfile(
        perfettoResult: PerfettoResult,
        rumErrorId: String,
        rumContext: ProfilingRumContext
    ) {
        val resultFilePath = perfettoResult.resultFilePath
        val operation = perfettoResult.startReason.value
        val detectedAtMs = perfettoResult.start
        val feature = sdkCore.getFeature(Feature.PROFILING_FEATURE_NAME)
        if (feature == null) {
            fileDeleteSafe(resultFilePath, sdkCore.internalLogger)
            return
        }
        feature.withWriteContext { context, writeScope ->
            writeScope { writer ->
                synchronized(this) {
                    val metadata = buildMetadataOrDrop(
                        perfettoFilePath = resultFilePath,
                        rumMobileEventsJson = buildTriggerRumMobileEventsJson(rumErrorId, detectedAtMs),
                        startReason = operation,
                        hasRumErrorId = rumErrorId.isNotEmpty()
                    )
                    if (metadata == null) {
                        fileDeleteSafe(resultFilePath, sdkCore.internalLogger)
                        return@synchronized
                    }
                    val profileEvent = ProfileEvent(
                        start = formatIsoUtc(detectedAtMs),
                        end = formatIsoUtc(perfettoResult.end),
                        attachments = listOf(PERFETTO_ATTACHMENT_NAME, RUM_MOBILE_EVENTS_ATTACHMENT_NAME),
                        family = ProfileEvent.Family.ANDROID,
                        runtime = ProfileEvent.Family.ANDROID,
                        version = VERSION_NUMBER,
                        tagsProfiler = buildTags(context, operation, perfettoResult.profileTypes),
                        application = ProfileEvent.Application(id = rumContext.applicationId),
                        session = ProfileEvent.Session(id = rumContext.sessionId),
                        view = ProfileEvent.View(
                            id = listOfNotNull(rumContext.viewId),
                            name = listOfNotNull(rumContext.viewName)
                        ),
                        error = ProfileEvent.Error(id = listOfNotNull(rumErrorId.ifEmpty { null })),
                        dd = ProfileEvent.Dd(bootNtp = perfettoResult.bootNtpOffsetNs)
                    )
                    val serialized = profileEvent.toJson().toString().toByteArray(Charsets.UTF_8)
                    logWriteResultMetric(
                        dropped = false,
                        dropReason = null,
                        startReason = operation,
                        hasRumErrorId = rumErrorId.isNotEmpty(),
                        profileSizeBytes = metadata.sizeBytes,
                        profileCompressed = metadata.compressed
                    )
                    writer.write(
                        event = RawBatchEvent(data = serialized, metadata = metadata.bytes),
                        batchMetadata = null,
                        eventType = EventType.DEFAULT
                    )
                    fileDeleteSafe(resultFilePath, sdkCore.internalLogger)
                }
            }
        }
    }

    private fun writeBatchEvent(
        resultFilePath: String,
        buildEvent: (DatadogContext) -> RawBatchEvent?
    ) {
        val feature = sdkCore.getFeature(Feature.PROFILING_FEATURE_NAME)
        if (feature == null) {
            fileDeleteSafe(resultFilePath, sdkCore.internalLogger)
            return
        }
        feature.withWriteContext { context, writeScope ->
            writeScope { writer ->
                synchronized(this) {
                    buildEvent(context)?.let {
                        writer.write(
                            event = it,
                            batchMetadata = null,
                            eventType = EventType.DEFAULT
                        )
                    }
                    fileDeleteSafe(resultFilePath, sdkCore.internalLogger)
                }
            }
        }
    }

    private fun buildHeapRawBatchEvent(
        context: DatadogContext,
        profilingResult: PerfettoResult,
        memoryWarningEvents: List<ProfilerEvent.RumMemoryWarningEvent>
    ): RawBatchEvent? {
        val firstRumContext = memoryWarningEvents.firstOrNull()?.rumContext
        if (firstRumContext == null) {
            logWriteResultMetric(
                dropped = true,
                dropReason = DROP_REASON_NO_RUM_EVENTS,
                startReason = profilingResult.startReason.value,
                memoryWarningEvents = memoryWarningEvents
            )
            return null
        }
        return buildMetadataOrDrop(
            perfettoFilePath = profilingResult.resultFilePath,
            rumMobileEventsJson = buildMemoryWarningRumMobileEventsJson(memoryWarningEvents),
            startReason = profilingResult.startReason.value,
            memoryWarningEvents = memoryWarningEvents
        )?.let { metadata ->
            val profileEvent = createHeapProfileEvent(
                context = context,
                rumContext = firstRumContext,
                profilingResult = profilingResult,
                memoryWarningEvents = memoryWarningEvents
            )
            val serializedEvent = profileEvent.toJson().toString().toByteArray(Charsets.UTF_8)
            logWriteResultMetric(
                dropped = false,
                dropReason = null,
                startReason = profilingResult.startReason.value,
                memoryWarningEvents = memoryWarningEvents,
                profileSizeBytes = metadata.sizeBytes,
                profileCompressed = metadata.compressed
            )
            RawBatchEvent(data = serializedEvent, metadata = metadata.bytes)
        }
    }

    private fun buildRawBatchEvent(
        context: DatadogContext,
        profilingResult: PerfettoResult,
        longTaskEvents: List<ProfilerEvent.RumLongTaskEvent>,
        anrEvents: List<ProfilerEvent.RumAnrEvent>,
        vitalEvents: List<ProfilerEvent.RumVitalEvent>
    ): RawBatchEvent? {
        val dropReason = if (
            longTaskEvents.isEmpty() && anrEvents.isEmpty() && vitalEvents.isEmpty()
        ) {
            DROP_REASON_NO_RUM_EVENTS
        } else {
            null
        }
        if (dropReason != null) {
            logWriteResultMetric(
                dropped = true,
                dropReason = dropReason,
                startReason = profilingResult.startReason.value,
                longTaskEvents = longTaskEvents,
                anrEvents = anrEvents,
                vitalEvents = vitalEvents
            )
            return null
        }

        return assembleBatchEvent(context, profilingResult, longTaskEvents, anrEvents, vitalEvents)
    }

    private fun assembleBatchEvent(
        context: DatadogContext,
        profilingResult: PerfettoResult,
        longTaskEvents: List<ProfilerEvent.RumLongTaskEvent>,
        anrEvents: List<ProfilerEvent.RumAnrEvent>,
        vitalEvents: List<ProfilerEvent.RumVitalEvent>
    ): RawBatchEvent? {
        // Checked first: a profile without a RUM context is dropped anyway, so the trace must not be read and
        // compressed for nothing.
        val firstRumContext =
            longTaskEvents.firstOrNull()?.rumContext
                ?: anrEvents.firstOrNull()?.rumContext
                ?: vitalEvents.firstOrNull()?.rumContext
        if (firstRumContext == null) {
            logWriteResultMetric(
                dropped = true,
                dropReason = DROP_REASON_NO_RUM_CONTEXT,
                startReason = profilingResult.startReason.value,
                longTaskEvents = longTaskEvents,
                anrEvents = anrEvents,
                vitalEvents = vitalEvents
            )
            return null
        }
        return buildMetadataOrDrop(
            perfettoFilePath = profilingResult.resultFilePath,
            rumMobileEventsJson = buildRumMobileEventsJson(longTaskEvents, anrEvents, vitalEvents),
            startReason = profilingResult.startReason.value,
            longTaskEvents = longTaskEvents,
            anrEvents = anrEvents,
            vitalEvents = vitalEvents
        )?.let { metadata ->
            val profileEvent = createProfileEvent(
                context = context,
                rumContext = firstRumContext,
                profilingResult = profilingResult,
                longTaskEvents = longTaskEvents,
                anrEvents = anrEvents,
                vitalEvents = vitalEvents
            )
            val serializedEvent = profileEvent.toJson().toString().toByteArray(Charsets.UTF_8)
            logWriteResultMetric(
                dropped = false,
                dropReason = null,
                startReason = profilingResult.startReason.value,
                longTaskEvents = longTaskEvents,
                anrEvents = anrEvents,
                vitalEvents = vitalEvents,
                profileSizeBytes = metadata.sizeBytes,
                profileCompressed = metadata.compressed
            )
            RawBatchEvent(data = serializedEvent, metadata = metadata.bytes)
        }
    }

    @Suppress("LongParameterList")
    private fun logWriteResultMetric(
        dropped: Boolean,
        dropReason: String?,
        startReason: String,
        longTaskEvents: List<ProfilerEvent.RumLongTaskEvent>? = null,
        anrEvents: List<ProfilerEvent.RumAnrEvent>? = null,
        vitalEvents: List<ProfilerEvent.RumVitalEvent>? = null,
        memoryWarningEvents: List<ProfilerEvent.RumMemoryWarningEvent>? = null,
        hasRumErrorId: Boolean? = null,
        profileSizeBytes: Long? = null,
        profileCompressed: Boolean? = null
    ) {
        val writeResult = buildMap {
            put(KEY_DROPPED, dropped)
            put(KEY_DROP_REASON, dropReason)
            put(ProfilingTelemetry.KEY_START_REASON, startReason)
            longTaskEvents?.let { put(KEY_LONG_TASK_COUNT, it.size) }
            anrEvents?.let { put(KEY_ANR_COUNT, it.size) }
            vitalEvents?.let { put(KEY_VITAL_COUNT, it.size) }
            memoryWarningEvents?.let { put(KEY_MEMORY_WARNING_COUNT, it.size) }
            hasRumErrorId?.let { put(KEY_HAS_RUM_ERROR_ID, it) }
            profileSizeBytes?.let { put(KEY_PROFILE_SIZE_BYTES, it) }
            profileCompressed?.let { put(KEY_PROFILE_COMPRESSED, it) }
        }
        sdkCore.internalLogger.logMetric(
            messageBuilder = { ProfilingTelemetry.TELEMETRY_MSG_PROFILING_SESSION },
            additionalProperties = mapOf(
                ProfilingTelemetry.KEY_METRIC_TYPE to METRIC_TYPE_PROFILING_WRITE,
                KEY_PROFILING_WRITE to writeResult
            ),
            samplingRate = MethodCallSamplingRate.ALL.rate
        )
    }

    private fun createProfileEvent(
        context: DatadogContext,
        rumContext: ProfilingRumContext,
        profilingResult: PerfettoResult,
        longTaskEvents: List<ProfilerEvent.RumLongTaskEvent>,
        anrEvents: List<ProfilerEvent.RumAnrEvent>,
        vitalEvents: List<ProfilerEvent.RumVitalEvent>
    ): ProfileEvent {
        val viewIds = mutableSetOf<String>()
        val viewNames = mutableSetOf<String>()
        val longTaskIds = mutableSetOf<String>()
        val anrIds = mutableSetOf<String>()
        val vitalIds = mutableSetOf<String>()
        val vitalNames = mutableSetOf<String>()
        for (event in longTaskEvents) {
            longTaskIds.add(event.id)
            event.rumContext.viewId?.let { viewIds.add(it) }
            event.rumContext.viewName?.let { viewNames.add(it) }
        }
        for (event in anrEvents) {
            anrIds.add(event.id)
            event.rumContext.viewId?.let { viewIds.add(it) }
            event.rumContext.viewName?.let { viewNames.add(it) }
        }
        for (event in vitalEvents) {
            vitalIds.add(event.id)
            event.name?.let {
                vitalNames.add(it)
            }
            event.rumContext.viewId?.let { viewIds.add(it) }
            event.rumContext.viewName?.let { viewNames.add(it) }
        }
        val bootNtp = sdkCore.timeProvider.bootNtpOffsetNs()
        return ProfileEvent(
            start = formatIsoUtc(profilingResult.start),
            end = formatIsoUtc(profilingResult.end),
            attachments = listOf(
                PERFETTO_ATTACHMENT_NAME,
                RUM_MOBILE_EVENTS_ATTACHMENT_NAME
            ),
            family = ProfileEvent.Family.ANDROID,
            runtime = ProfileEvent.Family.ANDROID,
            version = VERSION_NUMBER,
            tagsProfiler = buildTags(context, profilingResult.startReason.value, profilingResult.profileTypes),
            application = ProfileEvent.Application(id = rumContext.applicationId),
            session = ProfileEvent.Session(id = rumContext.sessionId),
            longTask = ProfileEvent.LongTask(id = longTaskIds.toList()),
            error = ProfileEvent.Error(id = anrIds.toList()),
            vital = ProfileEvent.Vital(id = vitalIds.toList(), label = vitalNames.toList()),
            view = ProfileEvent.View(
                id = viewIds.toList(),
                name = viewNames.toList()
            ),
            dd = ProfileEvent.Dd(bootNtp = bootNtp)
        )
    }

    private fun buildRumMobileEventsJson(
        longTasks: List<ProfilerEvent.RumLongTaskEvent>,
        anrEvents: List<ProfilerEvent.RumAnrEvent>,
        vitalEvents: List<ProfilerEvent.RumVitalEvent>
    ): ByteArray {
        val rumMobileEvents = mutableListOf<RumMetadataEvent>()
        anrEvents.forEach {
            rumMobileEvents += RumMetadataEvent(
                id = it.id,
                type = RumMetadataEvent.Type.ERROR,
                startNs = TimeUnit.MILLISECONDS.toNanos(it.startMs),
                durationNs = it.durationNs
            )
        }
        longTasks.forEach {
            rumMobileEvents += RumMetadataEvent(
                id = it.id,
                type = RumMetadataEvent.Type.LONG_TASK,
                startNs = TimeUnit.MILLISECONDS.toNanos(it.startMs),
                durationNs = it.durationNs
            )
        }
        vitalEvents.forEach {
            rumMobileEvents += RumMetadataEvent(
                id = it.id,
                name = it.name,
                type = RumMetadataEvent.Type.VITAL,
                startNs = TimeUnit.MILLISECONDS.toNanos(it.startMs),
                durationNs = it.durationNs
            )
        }
        return serializeRumMobileEvents(rumMobileEvents)
    }

    private fun createHeapProfileEvent(
        context: DatadogContext,
        rumContext: ProfilingRumContext,
        profilingResult: PerfettoResult,
        memoryWarningEvents: List<ProfilerEvent.RumMemoryWarningEvent>
    ): ProfileEvent {
        val viewIds = mutableSetOf<String>()
        val viewNames = mutableSetOf<String>()
        val errorIds = mutableSetOf<String>()
        for (event in memoryWarningEvents) {
            errorIds.add(event.id)
            event.rumContext.viewId?.let { viewIds.add(it) }
            event.rumContext.viewName?.let { viewNames.add(it) }
        }
        val bootNtp = sdkCore.timeProvider.bootNtpOffsetNs()
        return ProfileEvent(
            start = formatIsoUtc(profilingResult.start),
            end = formatIsoUtc(profilingResult.end),
            attachments = listOf(
                PERFETTO_ATTACHMENT_NAME,
                RUM_MOBILE_EVENTS_ATTACHMENT_NAME
            ),
            family = ProfileEvent.Family.ANDROID,
            runtime = ProfileEvent.Family.ANDROID,
            version = VERSION_NUMBER,
            tagsProfiler = buildTags(context, profilingResult.startReason.value, profilingResult.profileTypes),
            application = ProfileEvent.Application(id = rumContext.applicationId),
            session = ProfileEvent.Session(id = rumContext.sessionId),
            error = ProfileEvent.Error(id = errorIds.toList()),
            view = ProfileEvent.View(
                id = viewIds.toList(),
                name = viewNames.toList()
            ),
            dd = ProfileEvent.Dd(bootNtp = bootNtp)
        )
    }

    private fun buildMemoryWarningRumMobileEventsJson(
        memoryWarningEvents: List<ProfilerEvent.RumMemoryWarningEvent>
    ): ByteArray {
        val rumMobileEvents = memoryWarningEvents.map {
            RumMetadataEvent(
                id = it.id,
                type = RumMetadataEvent.Type.ERROR,
                startNs = TimeUnit.MILLISECONDS.toNanos(it.timestampMs),
                durationNs = 0L
            )
        }
        return serializeRumMobileEvents(rumMobileEvents)
    }

    private fun buildTriggerRumMobileEventsJson(rumErrorId: String, detectedAtMs: Long): ByteArray {
        val rumMobileEvents = listOfNotNull(
            rumErrorId.ifEmpty { null }?.let {
                RumMetadataEvent(
                    id = it,
                    type = RumMetadataEvent.Type.ERROR,
                    startNs = TimeUnit.MILLISECONDS.toNanos(detectedAtMs),
                    durationNs = 0L
                )
            }
        )
        return serializeRumMobileEvents(rumMobileEvents)
    }

    private fun serializeRumMobileEvents(rumMobileEvents: List<RumMetadataEvent>): ByteArray {
        return JsonArray(rumMobileEvents.size).apply {
            rumMobileEvents.forEach {
                add(it.toJson())
            }
        }.toString().toByteArray(Charsets.UTF_8)
    }

    private fun buildTags(
        context: DatadogContext,
        operation: String,
        profileTypes: List<ProfileType>
    ): String = buildString {
        append("$TAG_KEY_SERVICE:${context.service}")
        append(",")
        append("$TAG_KEY_ENV:${context.env}")
        append(",")
        append("$TAG_KEY_VERSION:${context.version}")
        append(",")
        append("$TAG_KEY_SDK_VERSION:${context.sdkVersion}")
        append(",")
        append("$TAG_KEY_PROFILER_VERSION:${context.sdkVersion}")
        append(",")
        append("$TAG_KEY_RUNTIME_VERSION:${context.deviceInfo.osVersion}")
        append(",")
        append("$TAG_KEY_OPERATION:$operation")
        context.appBuildId?.let { buildId ->
            append(",")
            append("$TAG_KEY_BUILD_ID:$buildId")
        }
        profileTypes.forEach {
            append(",")
            append("$TAG_KEY_PROFILE_TYPE:${it.value}")
        }
    }

    /**
     * Builds the batch metadata blob (see [ProfilingBatchMetadata]: a header, the Perfetto trace bytes, then the
     * RUM mobile events) from the trace file: the gzip stream when it compresses, the raw trace when it does not.
     * Logs the dropped write metric and returns null when the profile is too large or unreadable.
     */
    @Suppress("LongParameterList")
    private fun buildMetadataOrDrop(
        perfettoFilePath: String,
        rumMobileEventsJson: ByteArray,
        startReason: String,
        longTaskEvents: List<ProfilerEvent.RumLongTaskEvent>? = null,
        anrEvents: List<ProfilerEvent.RumAnrEvent>? = null,
        vitalEvents: List<ProfilerEvent.RumVitalEvent>? = null,
        memoryWarningEvents: List<ProfilerEvent.RumMemoryWarningEvent>? = null,
        hasRumErrorId: Boolean? = null
    ): PerfettoMetadata? {
        val logDrop = { dropReason: String, sizeBytes: Long?, compressed: Boolean? ->
            logWriteResultMetric(
                dropped = true,
                dropReason = dropReason,
                startReason = startReason,
                longTaskEvents = longTaskEvents,
                anrEvents = anrEvents,
                vitalEvents = vitalEvents,
                memoryWarningEvents = memoryWarningEvents,
                hasRumErrorId = hasRumErrorId,
                profileSizeBytes = sizeBytes,
                profileCompressed = compressed
            )
        }
        return when (val result = compressFile(File(perfettoFilePath))) {
            is CompressionResult.Compressed -> encodeCompressedOrNull(
                compressed = result,
                rumMobileEventsJson = rumMobileEventsJson,
                logDrop = logDrop
            )

            is CompressionResult.Raw -> encodeRawOrNull(
                perfettoFilePath = perfettoFilePath,
                sizeBytes = result.sizeBytes,
                rumMobileEventsJson = rumMobileEventsJson,
                logDrop = logDrop
            )

            is CompressionResult.TooLarge -> {
                // profile_compressed is true when the size is the compressed bytes reached, false for the raw size
                logDrop(DROP_REASON_PROFILE_TOO_LARGE, result.sizeBytes, result.compressed)
                null
            }

            CompressionResult.Unreadable -> {
                logDrop(DROP_REASON_PERFETTO_UNREADABLE, null, null)
                null
            }
        }
    }

    private fun encodeCompressedOrNull(
        compressed: CompressionResult.Compressed,
        rumMobileEventsJson: ByteArray,
        logDrop: (String, Long?, Boolean?) -> Unit
    ): PerfettoMetadata? {
        @Suppress("UnsafeThirdPartyFunctionCall") // The byte array is non-null; the constructor only throws NPE on null
        val traceStream = ByteArrayInputStream(compressed.bytes)
        val metadata = ProfilingBatchMetadata.encode(traceStream, compressed.bytes.size, rumMobileEventsJson)
        return if (metadata == null) {
            logDrop(DROP_REASON_PERFETTO_UNREADABLE, null, null)
            null
        } else {
            PerfettoMetadata(metadata, compressed.bytes.size.toLong(), compressed = true)
        }
    }

    // The raw trace is streamed into the blob. A file truncated or grown after it was measured is
    // rejected by the encoder, since its size no longer matches.
    private fun encodeRawOrNull(
        perfettoFilePath: String,
        sizeBytes: Long,
        rumMobileEventsJson: ByteArray,
        logDrop: (String, Long?, Boolean?) -> Unit
    ): PerfettoMetadata? {
        return try {
            FileInputStream(perfettoFilePath).use { input ->
                ProfilingBatchMetadata.encode(input, sizeBytes.toInt(), rumMobileEventsJson)
            }
        } catch (e: IOException) {
            logReadFailure(e)
            null
        } catch (e: SecurityException) {
            logReadFailure(e)
            null
        }?.let { PerfettoMetadata(it, sizeBytes, compressed = false) } ?: run {
            logDrop(DROP_REASON_PERFETTO_UNREADABLE, null, null)
            null
        }
    }

    private fun logReadFailure(e: Exception) {
        sdkCore.internalLogger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            { ERROR_READ_PERFETTO_FILE },
            e
        )
    }

    private class PerfettoMetadata(val bytes: ByteArray, val sizeBytes: Long, val compressed: Boolean)

    companion object {
        internal const val METRIC_TYPE_PROFILING_WRITE = "profiling write"
        internal const val KEY_PROFILING_WRITE = "profiling_write"
        internal const val KEY_DROPPED = "dropped"
        internal const val KEY_DROP_REASON = "drop_reason"
        internal const val KEY_LONG_TASK_COUNT = "long_task_count"
        internal const val KEY_ANR_COUNT = "anr_count"
        internal const val KEY_VITAL_COUNT = "vital_count"
        internal const val KEY_MEMORY_WARNING_COUNT = "memory_warning_count"
        internal const val DROP_REASON_NO_RUM_EVENTS = "no_rum_events"
        internal const val DROP_REASON_PERFETTO_UNREADABLE = "perfetto_unreadable"
        internal const val DROP_REASON_NO_RUM_CONTEXT = "no_rum_context"
        internal const val KEY_HAS_RUM_ERROR_ID = "has_rum_error_id"
        internal const val KEY_PROFILE_SIZE_BYTES = "profile_size_bytes"
        internal const val DROP_REASON_PROFILE_TOO_LARGE = "profile_too_large"

        // The Datadog profiling intake rejects requests larger than 30 MiB; checked against the stored attachment:
        // the compressed size when compressing, the raw size on the fallback.
        internal const val MAX_PROFILE_SIZE_BYTES = 30 * 1024 * 1024

        internal const val KEY_PROFILE_COMPRESSED = "profile_compressed"
        internal const val ERROR_READ_PERFETTO_FILE = "Unable to read the perfetto profile file"

        private const val TAG_KEY_SERVICE = "service"
        private const val TAG_KEY_VERSION = "version"
        private const val TAG_KEY_BUILD_ID = "build_id"
        private const val TAG_KEY_SDK_VERSION = "sdk_version"
        private const val TAG_KEY_PROFILER_VERSION = "profiler_version"
        private const val TAG_KEY_RUNTIME_VERSION = "runtime_version"
        private const val TAG_KEY_ENV = "env"
        private const val TAG_KEY_OPERATION = "operation"
        private const val TAG_KEY_PROFILE_TYPE = "profile_type"
        internal const val PERFETTO_ATTACHMENT_NAME = "perfetto.proto"
        internal const val RUM_MOBILE_EVENTS_ATTACHMENT_NAME = "rum-mobile-events.json"

        // Only `4` is supported by profiling Backend
        private const val VERSION_NUMBER = 4L
    }
}
