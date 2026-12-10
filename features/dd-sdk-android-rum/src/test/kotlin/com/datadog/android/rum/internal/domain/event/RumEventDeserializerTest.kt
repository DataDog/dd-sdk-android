/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.domain.event

import com.datadog.android.rum.model.ActionEvent
import com.datadog.android.rum.model.ErrorEvent
import com.datadog.android.rum.model.LongTaskEvent
import com.datadog.android.rum.model.ResourceEvent
import com.datadog.android.rum.model.ViewEvent
import com.datadog.android.rum.model.ViewUpdateEvent
import com.datadog.android.rum.utils.assertj.DeserializedMapAssert
import com.datadog.android.rum.utils.assertj.DeserializedViewEventAssert.Companion.assertThat
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.telemetry.model.TelemetryDebugEvent
import com.datadog.android.telemetry.model.TelemetryErrorEvent
import com.datadog.tools.unit.assertj.withGsonIntEqualsForFields
import com.google.gson.JsonParser
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.function.BiPredicate
import kotlin.math.abs
import com.datadog.android.rum.utils.assertj.DeserializedViewUpdateEventAssert.Companion.assertThat as assertViewUpdateEvent

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(value = Configurator::class)
internal class RumEventDeserializerTest {

    lateinit var testedDeserializer: RumEventDeserializer

    // we use a NoOpDataConstraints to avoid flaky tests
    private val serializer: RumEventSerializer = RumEventSerializer(
        mock(),
        mock {
            whenever(
                it.validateAttributes<Any?>(
                    any(),
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull()
                )
            ).thenAnswer { invocation ->
                invocation.getArgument(0)
            }
            whenever(it.validateTags(any())).thenAnswer { invocation ->
                invocation.getArgument(0)
            }
            whenever(it.validateTimings(any())).thenAnswer { invocation ->
                invocation.getArgument(0)
            }
        }
    )

    @BeforeEach
    fun `set up`() {
        testedDeserializer = RumEventDeserializer(internalLogger = mock())
    }

    // region UnitTests

    @Test
    fun `M deserialize a serialized RUM ViewEvent W deserialize()`(
        forge: Forge
    ) {
        // GIVEN
        val fakeViewEvent = forge.getForgery(ViewEvent::class.java)
        val serializedEvent = JsonParser.parseString(serializer.serialize(fakeViewEvent))
            .asJsonObject

        // WHEN
        val deserializedEvent = testedDeserializer.deserialize(serializedEvent) as ViewEvent

        // THEN
        assertThat(deserializedEvent).isEqualTo(fakeViewEvent)
    }

    @Test
    fun `M deserialize a serialized RUM ViewUpdateEvent W deserialize()`(
        forge: Forge
    ) {
        // GIVEN
        val fakeViewUpdateEvent = forge.getForgery<ViewUpdateEvent>()
        val serializedEvent = JsonParser.parseString(serializer.serialize(fakeViewUpdateEvent))
            .asJsonObject

        // WHEN
        val deserializedEvent = testedDeserializer.deserialize(serializedEvent) as ViewUpdateEvent

        // THEN
        assertViewUpdateEvent(deserializedEvent).isEqualTo(fakeViewUpdateEvent)
    }

    @Test
    fun `M deserialize a serialized RUM ResourceEvent W deserialize()`(
        forge: Forge
    ) {
        // GIVEN
        val fakeResourceEvent = forge.getForgery(ResourceEvent::class.java)
        val serializedEvent = JsonParser.parseString(serializer.serialize(fakeResourceEvent))
            .asJsonObject

        // WHEN
        val deserializedEvent = testedDeserializer.deserialize(serializedEvent) as ResourceEvent

        // THEN
        assertDeserializedEventMatches(deserializedEvent, fakeResourceEvent) {
            listOf(it.context?.additionalProperties, it.usr?.additionalProperties, it.account?.additionalProperties)
        }
    }

    @Test
    fun `M deserialize a serialized RUM ActionEvent W deserialize()`(
        forge: Forge
    ) {
        // GIVEN
        val fakeActionEvent = forge.getForgery(ActionEvent::class.java)
        val serializedEvent = JsonParser.parseString(serializer.serialize(fakeActionEvent))
            .asJsonObject

        // WHEN
        val deserializedEvent = testedDeserializer.deserialize(serializedEvent) as ActionEvent

        // THEN
        assertDeserializedEventMatches(deserializedEvent, fakeActionEvent) {
            listOf(it.context?.additionalProperties, it.usr?.additionalProperties, it.account?.additionalProperties)
        }
    }

    @Test
    fun `M deserialize a serialized RUM ErrorEvent W deserialize()`(
        forge: Forge
    ) {
        // GIVEN
        val fakeErrorEvent = forge.getForgery(ErrorEvent::class.java)
        val serializedEvent = JsonParser.parseString(serializer.serialize(fakeErrorEvent))
            .asJsonObject

        // WHEN
        val deserializedEvent = testedDeserializer.deserialize(serializedEvent) as ErrorEvent

        // THEN
        assertDeserializedEventMatches(deserializedEvent, fakeErrorEvent) {
            listOf(it.context?.additionalProperties, it.usr?.additionalProperties, it.account?.additionalProperties)
        }
    }

    @Test
    fun `M deserialize a serialized RUM LongTaskEvent W deserialize()`(
        forge: Forge
    ) {
        // GIVEN
        val fakeLongTaskEvent = forge.getForgery(LongTaskEvent::class.java)
        val serializedEvent = JsonParser.parseString(serializer.serialize(fakeLongTaskEvent))
            .asJsonObject

        // WHEN
        val deserializedEvent = testedDeserializer.deserialize(serializedEvent) as LongTaskEvent

        // THEN
        assertDeserializedEventMatches(deserializedEvent, fakeLongTaskEvent) {
            listOf(it.context?.additionalProperties, it.usr?.additionalProperties, it.account?.additionalProperties)
        }
    }

    @Test
    fun `M deserialize a serialized RUM TelemetryDebugEvent W deserialize()`(
        forge: Forge
    ) {
        // GIVEN
        val fakeTelemetryDebugEvent = forge.getForgery(TelemetryDebugEvent::class.java)
        val serializedEvent = JsonParser.parseString(serializer.serialize(fakeTelemetryDebugEvent))
            .asJsonObject

        // WHEN
        val deserializedEvent = testedDeserializer.deserialize(serializedEvent)
            as TelemetryDebugEvent

        // THEN
        assertThat(deserializedEvent)
            .usingRecursiveComparison()
            .isEqualTo(fakeTelemetryDebugEvent)
    }

    @Test
    fun `M deserialize a serialized RUM TelemetryErrorEvent W deserialize()`(
        forge: Forge
    ) {
        // GIVEN
        val fakeTelemetryErrorEvent = forge.getForgery(TelemetryErrorEvent::class.java)
        val serializedEvent = JsonParser.parseString(serializer.serialize(fakeTelemetryErrorEvent))
            .asJsonObject

        // WHEN
        val deserializedEvent = testedDeserializer.deserialize(serializedEvent)
            as TelemetryErrorEvent

        // THEN
        assertThat(deserializedEvent)
            .usingRecursiveComparison()
            .isEqualTo(fakeTelemetryErrorEvent)
    }

    @Test
    fun `M return null W deserialize { wrong bundled RUM event type }`() {
        // GIVEN
        val fakeBadFormatEvent = Any()
        val serializedEvent = JsonParser.parseString(serializer.serialize(fakeBadFormatEvent))
            .asJsonObject

        // WHEN
        val deserializedEvent = testedDeserializer.deserialize(serializedEvent)

        // THEN
        assertThat(deserializedEvent).isNull()
    }

    @Test
    fun `M return null W deserialize { wrong status for telemetry type }`(
        forge: Forge
    ) {
        // GIVEN
        val fakeTelemetryEvent = forge.anElementFrom(
            forge.getForgery(TelemetryErrorEvent::class.java),
            forge.getForgery(TelemetryDebugEvent::class.java)
        )
        val serializedEvent = serializer.serialize(fakeTelemetryEvent)

        val eventWithWrongStatus = JsonParser.parseString(serializedEvent)
            .asJsonObject
            .apply {
                val telemetry = getAsJsonObject("telemetry")
                telemetry.addProperty("status", forge.anAlphabeticalString())
            }

        // WHEN
        val deserializedEvent = testedDeserializer.deserialize(eventWithWrongStatus)

        // THEN
        assertThat(deserializedEvent).isNull()
    }

    // endregion

    private fun <T : Any> assertDeserializedEventMatches(
        actual: T,
        expected: T,
        additionalProperties: (T) -> List<Map<String, Any?>?>
    ) {
        val deviceLevelsMatch = BiPredicate<Number?, Number?> { actualLevel, expectedLevel ->
            if (actualLevel == null || expectedLevel == null) {
                actualLevel == expectedLevel
            } else {
                abs(actualLevel.toDouble() - expectedLevel.toDouble()) <= 0.00001
            }
        }
        assertThat(actual)
            .usingRecursiveComparison()
            .ignoringFields("context.additionalProperties", "usr.additionalProperties", "account.additionalProperties")
            .withGsonIntEqualsForFields("device.totalRam", "device.logicalCpuCount")
            .withEqualsForFields(deviceLevelsMatch, "device.batteryLevel", "device.brightnessLevel")
            .isEqualTo(expected)

        additionalProperties(actual).zip(additionalProperties(expected)).forEach { (actualMap, expectedMap) ->
            DeserializedMapAssert.assertThat(actualMap.orEmpty()).isEqualTo(expectedMap.orEmpty())
        }
    }
}
