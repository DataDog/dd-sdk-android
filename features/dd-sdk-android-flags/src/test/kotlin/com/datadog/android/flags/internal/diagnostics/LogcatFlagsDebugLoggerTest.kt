/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.diagnostics

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.internal.FlagsFeature
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class LogcatFlagsDebugLoggerTest {

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @StringForgery
    lateinit var fakeClientName: String

    @StringForgery(regex = "[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    lateinit var fakeInstanceId: String

    @LongForgery(min = 1L)
    var fakeTimestampMs: Long = 0L

    private val writtenMessages = mutableListOf<String>()

    private lateinit var testedLogger: LogcatFlagsDebugLogger

    @BeforeEach
    fun `set up`() {
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeTimestampMs
        testedLogger = LogcatFlagsDebugLogger(mockInternalLogger, mockTimeProvider, fakeClientName, fakeInstanceId)
    }

    @Test
    fun `M not build details W event() {DEBUG verbosity disabled}`(
        @StringForgery fakeEventName: String
    ) {
        // Given
        var detailsBuilt = false

        // When
        testedLogger.event(fakeEventName) {
            detailsBuilt = true
            mapOf("value" to ThrowingToString())
        }

        // Then
        verify(mockInternalLogger).log(
            eq(InternalLogger.Level.DEBUG),
            eq(InternalLogger.Target.USER),
            any(),
            isNull(),
            eq(false),
            isNull()
        )
        assertThat(detailsBuilt).isFalse()
    }

    @Test
    fun `M write one prefixed JSON record W event() {DEBUG verbosity enabled}`(
        @StringForgery fakeEventName: String,
        @StringForgery fakeKey: String,
        @StringForgery fakeValue: String
    ) {
        // Given
        enableDebugRecords()

        // When
        testedLogger.event(fakeEventName) { mapOf(fakeKey to fakeValue) }

        // Then
        assertThat(writtenMessages).hasSize(1)
        val record = parseRecord(writtenMessages.single())
        assertThat(record.getString("event")).isEqualTo(fakeEventName)
        assertThat(record.getString("sdk")).isEqualTo(LogcatFlagsDebugLogger.SDK)
        assertThat(record.getString("platform")).isEqualTo(LogcatFlagsDebugLogger.PLATFORM)
        assertThat(record.getString("client")).isEqualTo(fakeClientName)
        assertThat(record.getString("providerInstanceId")).isEqualTo(fakeInstanceId)
        assertThat(record.getLong("sequence")).isEqualTo(1L)
        assertThat(record.getLong("timestamp")).isEqualTo(fakeTimestampMs)
        assertThat(record.getString("component")).isEqualTo(LogcatFlagsDebugLogger.COMPONENT_CLIENT)
        assertThat(record.getJSONObject("details").getString(fakeKey)).isEqualTo(fakeValue)
        assertThat(record.has("diagnosticTruncation")).isFalse()
    }

    @Test
    fun `M share the sequence and use the component W child() + event()`(
        @StringForgery fakeComponent: String,
        @StringForgery fakeEventName: String
    ) {
        // Given
        enableDebugRecords()
        val child = testedLogger.child(fakeComponent)

        // When
        testedLogger.event(fakeEventName) { emptyMap() }
        child.event(fakeEventName) { emptyMap() }

        // Then
        val records = writtenMessages.map { parseRecord(it) }
        assertThat(records.map { it.getLong("sequence") }).isEqualTo(listOf(1L, 2L))
        assertThat(records[1].getString("component")).isEqualTo(fakeComponent)
        assertThat(records[1].getString("providerInstanceId")).isEqualTo(fakeInstanceId)
        assertThat(records[1].getString("client")).isEqualTo(fakeClientName)
    }

    @Test
    fun `M split the record into chunks W event() {record above Logcat size}`(
        forge: Forge,
        @StringForgery fakeEventName: String
    ) {
        // Given
        enableDebugRecords()
        val fakeValue = forge.aString(size = 4 * LogcatFlagsDebugLogger.MAX_RECORD_BYTES) {
            anElementFrom('a', '"', '\\', '\n', 'é', '中')
        } + "😀"

        // When
        testedLogger.event(fakeEventName) { mapOf("value" to fakeValue) }

        // Then
        assertThat(writtenMessages.size).isGreaterThan(1)
        val chunks = writtenMessages.map { parseRecord(it) }
        chunks.forEachIndexed { index, chunk ->
            assertThat(chunk.getString("event")).isEqualTo(LogcatFlagsDebugLogger.CHUNK_EVENT)
            assertThat(chunk.getLong("sequence")).isEqualTo(1L)
            assertThat(chunk.getInt("chunk")).isEqualTo(index + 1)
            assertThat(chunk.getInt("chunks")).isEqualTo(chunks.size)
        }
        writtenMessages.forEach { message ->
            val record = message.removePrefix(PREFIX)
            assertThat(DebugJsonWriter.utf8Size(record)).isLessThanOrEqualTo(LogcatFlagsDebugLogger.MAX_RECORD_BYTES)
        }
        val record = JSONObject(chunks.joinToString(separator = "") { it.getString("data") })
        assertThat(record.getString("event")).isEqualTo(fakeEventName)
        assertThat(record.getJSONObject("details").getString("value")).isEqualTo(fakeValue)
    }

    @Test
    fun `M replace the details W event() {details above size limit}`(
        @StringForgery fakeEventName: String
    ) {
        // Given
        enableDebugRecords()
        val fakeValue = "a".repeat(LogcatFlagsDebugLogger.MAX_DETAILS_BYTES)

        // When
        testedLogger.event(fakeEventName) { mapOf("value" to fakeValue) }

        // Then
        val record = parseRecord(writtenMessages.single())
        assertThat(record.getString("details")).isEqualTo(DebugJsonWriter.TRUNCATED)
        assertThat(record.getJSONObject("diagnosticTruncation").getInt("encodedBytes"))
            .isGreaterThan(LogcatFlagsDebugLogger.MAX_DETAILS_BYTES)
    }

    @Test
    fun `M report the truncation W event() {details above depth and node limits}`(
        @StringForgery fakeEventName: String
    ) {
        // Given
        enableDebugRecords()
        var nested: Any = "leaf"
        repeat(DebugJsonWriter.MAX_DEPTH + 1) { nested = mapOf("child" to nested) }
        val values = List(DebugJsonWriter.MAX_NODES) { it }

        // When
        testedLogger.event(fakeEventName) { mapOf("nested" to nested, "values" to values) }

        // Then
        val record = JSONObject(writtenMessages.joinToString(separator = "") { parseRecord(it).getString("data") })
        val truncation = record.getJSONObject("diagnosticTruncation")
        assertThat(truncation.getInt("depth")).isEqualTo(1)
        assertThat(truncation.getInt("nodes")).isGreaterThan(0)
    }

    @Test
    fun `M write a failure record W event() {details throws}`(
        @StringForgery fakeEventName: String,
        @StringForgery fakeMessage: String
    ) {
        // Given
        enableDebugRecords()
        val fakeException = IllegalStateException(fakeMessage)

        // When
        assertDoesNotThrow { testedLogger.event(fakeEventName) { throw fakeException } }

        // Then
        val failure = parseRecord(writtenMessages.single())
        assertThat(failure.getString("event")).isEqualTo(LogcatFlagsDebugLogger.FAILURE_EVENT)
        assertThat(failure.getString("failedEvent")).isEqualTo(fakeEventName)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.USER,
            { it.contains(LogcatFlagsDebugLogger.FAILURE_EVENT) },
            throwable = fakeException,
            onlyOnce = true
        )
    }

    @Test
    fun `M not throw W event() {logger throws}`(
        @StringForgery fakeEventName: String,
        @StringForgery fakeMessage: String
    ) {
        // Given
        whenever(
            mockInternalLogger.log(
                eq(InternalLogger.Level.DEBUG),
                eq(InternalLogger.Target.USER),
                any(),
                anyOrNull(),
                any(),
                anyOrNull()
            )
        ) doThrow IllegalStateException(fakeMessage)

        // When / Then
        assertDoesNotThrow { testedLogger.event(fakeEventName) { emptyMap() } }
    }

    private fun enableDebugRecords() {
        whenever(
            mockInternalLogger.log(
                any<InternalLogger.Level>(),
                any<InternalLogger.Target>(),
                any(),
                anyOrNull(),
                any(),
                anyOrNull()
            )
        ) doAnswer {
            writtenMessages.add(it.getArgument<() -> String>(2).invoke())
            Unit
        }
    }

    private fun parseRecord(message: String): JSONObject {
        assertThat(message).startsWith(PREFIX)
        return JSONObject(message.removePrefix(PREFIX))
    }

    private class ThrowingToString {
        override fun toString(): String = error("The debug record was rendered")
    }

    companion object {
        private const val PREFIX = "${FlagsFeature.LOG_TAG} "
    }
}
