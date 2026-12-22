/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.diagnostics

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.internal.FlagsFeature
import com.datadog.android.internal.time.TimeProvider
import java.util.concurrent.atomic.AtomicLong

/**
 * Writes each debug record as one JSON object to Logcat, through the user target of [InternalLogger] at DEBUG level.
 *
 * Each record starts with the feature flags log prefix. `InternalLogger` runs the record builder only at DEBUG
 * verbosity, so the records cost no serialization when they are disabled. A record above the Logcat entry size is
 * split into `debug.chunk` records; their `data` fields, in `chunk` order, give the record text.
 *
 * @param internalLogger writes the records.
 * @param timeProvider gives the record timestamps.
 * @param client the name of the flags client.
 * @param providerInstanceId the ID that the client also sends in its assignment requests.
 * @param component the client part that writes the records.
 * @param sequence orders the records of the client and of its child loggers.
 */
internal class LogcatFlagsDebugLogger private constructor(
    private val internalLogger: InternalLogger,
    private val timeProvider: TimeProvider,
    private val client: String,
    private val providerInstanceId: String,
    private val component: String,
    private val sequence: AtomicLong
) : FlagsDebugLogger {

    constructor(
        internalLogger: InternalLogger,
        timeProvider: TimeProvider,
        client: String,
        providerInstanceId: String
    ) : this(internalLogger, timeProvider, client, providerInstanceId, COMPONENT_CLIENT, AtomicLong(0))

    override fun event(name: String, details: () -> Map<String, Any?>) {
        var records: List<String> = emptyList()
        // InternalLogger runs this builder only at DEBUG verbosity, so the first record also gates the chunks.
        val written = write(name) {
            records = render(name, details)
            records[0]
        }
        if (!written) return
        for (index in 1 until records.size) {
            val record = records[index]
            if (!write(name) { record }) return
        }
    }

    override fun child(component: String): FlagsDebugLogger =
        LogcatFlagsDebugLogger(internalLogger, timeProvider, client, providerInstanceId, component, sequence)

    private fun write(eventName: String, record: () -> String): Boolean = try {
        internalLogger.log(InternalLogger.Level.DEBUG, InternalLogger.Target.USER, { prefixed(record()) })
        true
    } catch (
        // Records render customer values and call their toString(). Debug output must not change flag behavior.
        @Suppress("TooGenericExceptionCaught")
        exception: Exception
    ) {
        reportFailure(eventName, exception)
        false
    }

    private fun reportFailure(eventName: String, exception: Exception) {
        try {
            internalLogger.log(
                level = InternalLogger.Level.DEBUG,
                target = InternalLogger.Target.USER,
                messageBuilder = {
                    prefixed(
                        DebugJsonWriter().write(
                            mapOf(
                                EVENT_FIELD to FAILURE_EVENT,
                                CLIENT_FIELD to client,
                                PROVIDER_INSTANCE_ID_FIELD to providerInstanceId,
                                "component" to component,
                                "failedEvent" to eventName
                            )
                        ).toString()
                    )
                },
                throwable = exception,
                onlyOnce = true
            )
        } catch (
            // The sink itself failed, so no other place can report the failure.
            @Suppress("TooGenericExceptionCaught", "SwallowedException")
            sinkException: Exception
        ) {
            Unit
        }
    }

    private fun render(name: String, details: () -> Map<String, Any?>): List<String> {
        val sequenceNumber = sequence.incrementAndGet()
        val detailsWriter = DebugJsonWriter().write(details())
        var detailsJson = detailsWriter.toString()
        val truncation = mutableMapOf<String, Int>()
        if (detailsWriter.truncatedDepth > 0) truncation["depth"] = detailsWriter.truncatedDepth
        if (detailsWriter.truncatedNodes > 0) truncation["nodes"] = detailsWriter.truncatedNodes
        val detailsBytes = DebugJsonWriter.utf8Size(detailsJson)
        if (detailsBytes > MAX_DETAILS_BYTES) {
            truncation["encodedBytes"] = detailsBytes
            detailsJson = DebugJsonWriter().write(DebugJsonWriter.TRUNCATED).toString()
        }
        val envelope = mutableMapOf<String, Any?>(
            EVENT_FIELD to name,
            "sdk" to SDK,
            "platform" to PLATFORM,
            CLIENT_FIELD to client,
            PROVIDER_INSTANCE_ID_FIELD to providerInstanceId,
            "sequence" to sequenceNumber,
            "timestamp" to timeProvider.getDeviceTimestampMillis(),
            "component" to component,
            "details" to RawJson(detailsJson)
        )
        if (truncation.isNotEmpty()) envelope["diagnosticTruncation"] = truncation
        val record = DebugJsonWriter().write(envelope).toString()
        if (DebugJsonWriter.utf8Size(record) <= MAX_RECORD_BYTES) return listOf(record)

        val overhead = DebugJsonWriter.utf8Size(chunk(sequenceNumber, MAX_CHUNK_COUNT, MAX_CHUNK_COUNT, ""))
        val parts = DebugJsonWriter.splitEscaped(
            record,
            (MAX_RECORD_BYTES - overhead).coerceAtLeast(MIN_CHUNK_DATA_BYTES)
        )
        return parts.mapIndexed { index, part -> chunk(sequenceNumber, index + 1, parts.size, part) }
    }

    private fun chunk(sequenceNumber: Long, index: Int, count: Int, data: String): String =
        DebugJsonWriter().write(
            mapOf(
                EVENT_FIELD to CHUNK_EVENT,
                CLIENT_FIELD to client,
                PROVIDER_INSTANCE_ID_FIELD to providerInstanceId,
                "sequence" to sequenceNumber,
                "chunk" to index,
                "chunks" to count,
                "data" to data
            )
        ).toString()

    private fun prefixed(record: String): String = "${FlagsFeature.LOG_TAG} $record"

    internal companion object {
        internal const val SDK = "dd-sdk-android"
        internal const val PLATFORM = "android"
        internal const val COMPONENT_CLIENT = "client"
        internal const val CHUNK_EVENT = "debug.chunk"
        internal const val FAILURE_EVENT = "debug.serialization_or_sink_failed"

        // Logcat truncates an entry at about 4 KB, and the SDK adds the instance name before the message.
        internal const val MAX_RECORD_BYTES = 3_000

        // Same limit as the browser SDK debug snapshots.
        internal const val MAX_DETAILS_BYTES = 1024 * 1024

        private const val EVENT_FIELD = "event"
        private const val CLIENT_FIELD = "client"
        private const val PROVIDER_INSTANCE_ID_FIELD = "providerInstanceId"
        private const val MAX_CHUNK_COUNT = 99_999
        private const val MIN_CHUNK_DATA_BYTES = 256
    }
}
