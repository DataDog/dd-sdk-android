/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.storage

import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.flags.internal.model.ExposureEvent
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.verify

@ExtendWith(MockitoExtension::class, ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ExposureEventRecordWriterTest {

    @Mock
    lateinit var mockEventBatchWriter: EventBatchWriter

    @StringForgery
    lateinit var fakeAllocationKey: String

    @StringForgery
    lateinit var fakeFlagKey: String

    @StringForgery
    lateinit var fakeVariantKey: String

    @StringForgery
    lateinit var fakeSubjectId: String

    @StringForgery
    lateinit var fakeAttributeKey: String

    @StringForgery
    lateinit var fakeAttributeValue: String

    @LongForgery
    var fakeTimestamp: Long = 0L

    private val testedWriter = ExposureEventRecordWriter()

    @Test
    fun `M write exposure event W write()`() {
        // Given
        val fakeAttributes = mapOf(fakeAttributeKey to fakeAttributeValue)
        val fakeEvent = ExposureEvent(
            timestamp = fakeTimestamp,
            allocation = ExposureEvent.Identifier(fakeAllocationKey),
            flag = ExposureEvent.Identifier(fakeFlagKey),
            variant = ExposureEvent.Identifier(fakeVariantKey),
            subject = ExposureEvent.Subject(
                fakeSubjectId,
                ExposureEvent.Attributes(fakeAttributes.toMutableMap())
            )
        )
        val expectedJson = fakeEvent.toJson().toString()
        val expectedBytes = expectedJson.toByteArray(Charsets.UTF_8)

        // When
        testedWriter.write(fakeEvent, mockEventBatchWriter)

        // Then
        val eventCaptor = argumentCaptor<RawBatchEvent>()
        verify(mockEventBatchWriter).write(
            event = eventCaptor.capture(),
            batchMetadata = isNull(),
            eventType = eq(EventType.DEFAULT)
        )

        val capturedEvent = eventCaptor.firstValue
        assertThat(capturedEvent.data).isEqualTo(expectedBytes)
    }

    @Test
    fun `M serialize event correctly W write() { complex attributes }`(forge: Forge) {
        // Given
        val complexAttributes = mapOf(
            "user_id" to forge.anAlphabeticalString(),
            "plan" to forge.anAlphabeticalString(),
            "age" to forge.anInt().toString(),
            "premium" to forge.aBool().toString(),
            "targeting_key" to forge.anAlphabeticalString()
        )
        val fakeEvent = ExposureEvent(
            timestamp = fakeTimestamp,
            allocation = ExposureEvent.Identifier(fakeAllocationKey),
            flag = ExposureEvent.Identifier(fakeFlagKey),
            variant = ExposureEvent.Identifier(fakeVariantKey),
            subject = ExposureEvent.Subject(
                fakeSubjectId,
                ExposureEvent.Attributes(complexAttributes.toMutableMap())
            )
        )

        // When
        testedWriter.write(fakeEvent, mockEventBatchWriter)

        // Then
        val eventCaptor = argumentCaptor<RawBatchEvent>()
        verify(mockEventBatchWriter).write(
            event = eventCaptor.capture(),
            batchMetadata = isNull(),
            eventType = eq(EventType.DEFAULT)
        )

        val capturedEvent = eventCaptor.firstValue
        val serializedData = String(capturedEvent.data, Charsets.UTF_8)

        assertThat(serializedData).contains("\"timestamp\":$fakeTimestamp")
        assertThat(serializedData).contains("\"key\":\"$fakeAllocationKey\"")
        assertThat(serializedData).contains("\"key\":\"$fakeFlagKey\"")
        assertThat(serializedData).contains("\"key\":\"$fakeVariantKey\"")
        assertThat(serializedData).contains("\"id\":\"$fakeSubjectId\"")

        complexAttributes.forEach { (key, value) ->
            assertThat(serializedData).contains("\"$key\":\"$value\"")
        }
    }

    @Test
    fun `M handle empty attributes W write() { subject with no attributes }`() {
        // Given
        val fakeEvent = ExposureEvent(
            timestamp = fakeTimestamp,
            allocation = ExposureEvent.Identifier(fakeAllocationKey),
            flag = ExposureEvent.Identifier(fakeFlagKey),
            variant = ExposureEvent.Identifier(fakeVariantKey),
            subject = ExposureEvent.Subject(
                fakeSubjectId,
                ExposureEvent.Attributes(mutableMapOf())
            )
        )

        // When
        testedWriter.write(fakeEvent, mockEventBatchWriter)

        // Then
        val eventCaptor = argumentCaptor<RawBatchEvent>()
        verify(mockEventBatchWriter).write(
            event = eventCaptor.capture(),
            batchMetadata = isNull(),
            eventType = eq(EventType.DEFAULT)
        )

        val capturedEvent = eventCaptor.firstValue
        val serializedData = String(capturedEvent.data, Charsets.UTF_8)

        // Verify basic structure is present even with empty attributes
        assertThat(serializedData).contains("\"timestamp\":$fakeTimestamp")
        assertThat(serializedData).contains("\"attributes\":{}")
    }
}
