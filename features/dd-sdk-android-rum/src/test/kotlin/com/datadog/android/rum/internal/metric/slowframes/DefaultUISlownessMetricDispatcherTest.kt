/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.rum.internal.metric.slowframes

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.InternalLogger.Target
import com.datadog.android.rum.configuration.SlowFramesConfiguration
import com.datadog.android.rum.internal.metric.slowframes.DefaultUISlownessMetricDispatcher.Companion.KEY_COUNT
import com.datadog.android.rum.internal.metric.slowframes.DefaultUISlownessMetricDispatcher.Companion.KEY_IGNORED_COUNT
import com.datadog.android.rum.internal.metric.slowframes.DefaultUISlownessMetricDispatcher.Companion.KEY_MISSED_COUNT
import com.datadog.android.rum.internal.metric.slowframes.DefaultUISlownessMetricDispatcher.Companion.KEY_RUM_UI_SLOWNESS
import com.datadog.android.rum.internal.metric.slowframes.DefaultUISlownessMetricDispatcher.Companion.KEY_SLOW_FRAMES
import com.datadog.android.rum.internal.metric.slowframes.DefaultUISlownessMetricDispatcher.Companion.KEY_VIEW_DURATION
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class DefaultUISlownessMetricDispatcherTest {

    @StringForgery
    lateinit var fakeViewId: String

    @FloatForgery(min = 0f, max = 100f)
    var fakeSamplingRate: Float = 0f

    @LongForgery(min = 1, max = 100)
    var fakeViewDurationNs: Long = 0

    @Forgery
    lateinit var fakeSlowFramesConfiguration: SlowFramesConfiguration

    @Mock
    private lateinit var mockInternalLogger: InternalLogger

    private lateinit var testedDispatcher: DefaultUISlownessMetricDispatcher

    @BeforeEach
    fun `set up`() {
        testedDispatcher = DefaultUISlownessMetricDispatcher(
            config = fakeSlowFramesConfiguration,
            internalLogger = mockInternalLogger,
            samplingRate = fakeSamplingRate
        )
    }

    @Test
    fun `M increment slowFramesCount W incrementSlowFrameCount`() {
        // Given
        testedDispatcher.onViewCreated(fakeViewId)

        // When
        testedDispatcher.incrementSlowFrameCount(fakeViewId)
        testedDispatcher.sendMetric(fakeViewId, fakeViewDurationNs)

        // Then
        val messageCaptor = argumentCaptor<() -> String>()
        val propertiesCaptor = argumentCaptor<Map<String, Any?>>()
        verify(mockInternalLogger).logMetric(
            messageCaptor.capture(),
            propertiesCaptor.capture(),
            eq(fakeSamplingRate),
            eq(null)
        )
        assertThat(messageCaptor.firstValue.invoke())
            .isEqualTo(DefaultUISlownessMetricDispatcher.UI_SLOWNESS_MESSAGE)
        assertThat(propertiesCaptor.firstValue.nestedValue(KEY_RUM_UI_SLOWNESS, KEY_SLOW_FRAMES, KEY_COUNT))
            .isEqualTo(1)
    }

    @Test
    fun `M increment ignoredFramesCount W incrementIgnoredFrameCount`() {
        // Given
        testedDispatcher.onViewCreated(fakeViewId)

        // When
        testedDispatcher.incrementIgnoredFrameCount(fakeViewId)
        testedDispatcher.sendMetric(fakeViewId, fakeViewDurationNs)

        // Then
        val messageCaptor = argumentCaptor<() -> String>()
        val propertiesCaptor = argumentCaptor<Map<String, Any?>>()
        verify(mockInternalLogger).logMetric(
            messageCaptor.capture(),
            propertiesCaptor.capture(),
            eq(fakeSamplingRate),
            eq(null)
        )
        assertThat(messageCaptor.firstValue.invoke())
            .isEqualTo(DefaultUISlownessMetricDispatcher.UI_SLOWNESS_MESSAGE)
        assertThat(propertiesCaptor.firstValue.nestedValue(KEY_RUM_UI_SLOWNESS, KEY_SLOW_FRAMES, KEY_IGNORED_COUNT))
            .isEqualTo(1)
    }

    @Test
    fun `M increment missedFramesCount W incrementMissedFrameCount`() {
        // Given
        testedDispatcher.onViewCreated(fakeViewId)

        // When
        testedDispatcher.incrementMissedFrameCount(fakeViewId)
        testedDispatcher.sendMetric(fakeViewId, fakeViewDurationNs)

        // Then
        val messageCaptor = argumentCaptor<() -> String>()
        val propertiesCaptor = argumentCaptor<Map<String, Any?>>()
        verify(mockInternalLogger).logMetric(
            messageCaptor.capture(),
            propertiesCaptor.capture(),
            eq(fakeSamplingRate),
            eq(null)
        )
        assertThat(messageCaptor.firstValue.invoke())
            .isEqualTo(DefaultUISlownessMetricDispatcher.UI_SLOWNESS_MESSAGE)
        assertThat(propertiesCaptor.firstValue.nestedValue(KEY_RUM_UI_SLOWNESS, KEY_SLOW_FRAMES, KEY_MISSED_COUNT))
            .isEqualTo(1)
    }

    @Test
    fun `M send view duration W sendMetric`() {
        // Given
        testedDispatcher.onViewCreated(fakeViewId)

        // When
        testedDispatcher.incrementMissedFrameCount(fakeViewId)
        testedDispatcher.sendMetric(fakeViewId, fakeViewDurationNs)

        // Then
        val messageCaptor = argumentCaptor<() -> String>()
        val propertiesCaptor = argumentCaptor<Map<String, Any?>>()
        verify(mockInternalLogger).logMetric(
            messageCaptor.capture(),
            propertiesCaptor.capture(),
            eq(fakeSamplingRate),
            eq(null)
        )
        assertThat(messageCaptor.firstValue.invoke())
            .isEqualTo(DefaultUISlownessMetricDispatcher.UI_SLOWNESS_MESSAGE)
        assertThat(propertiesCaptor.firstValue.nestedValue(KEY_RUM_UI_SLOWNESS, KEY_VIEW_DURATION))
            .isEqualTo(fakeViewDurationNs)
    }

    @Test
    fun `M send telemetry only once W sendMetric`() {
        // Given
        testedDispatcher.onViewCreated(fakeViewId)

        // When
        testedDispatcher.sendMetric(fakeViewId, fakeViewDurationNs)
        testedDispatcher.sendMetric(fakeViewId, fakeViewDurationNs)

        // Then
        argumentCaptor<() -> String> {
            verify(mockInternalLogger).logMetric(
                capture(),
                any(),
                eq(fakeSamplingRate),
                eq(null)
            )
            assertThat(firstValue.invoke()).isEqualTo(DefaultUISlownessMetricDispatcher.UI_SLOWNESS_MESSAGE)
        }
    }

    @Test
    fun `M log warning W sendMetric twice`() {
        // Given
        testedDispatcher.onViewCreated(fakeViewId)

        // When
        testedDispatcher.sendMetric(fakeViewId, fakeViewDurationNs)
        testedDispatcher.sendMetric(fakeViewId, fakeViewDurationNs)

        // Then
        argumentCaptor<() -> String> {
            verify(mockInternalLogger).log(
                level = eq(InternalLogger.Level.WARN),
                target = eq(Target.TELEMETRY),
                messageBuilder = capture(),
                throwable = eq(null),
                onlyOnce = eq(false),
                additionalProperties = eq(null)
            )
            assertThat(firstValue.invoke()).isEqualTo("No telemetry found for viewId=$fakeViewId")
        }
    }

    @Test
    fun `M not send metric W discardMetric + sendMetric`() {
        // Given
        testedDispatcher.onViewCreated(fakeViewId)

        // When
        testedDispatcher.discardMetric(fakeViewId)
        testedDispatcher.sendMetric(fakeViewId, fakeViewDurationNs)

        // Then
        verify(mockInternalLogger, never()).logMetric(any(), any(), any(), anyOrNull())
    }

    @Test
    fun `M samplingRate = 0,75 W sendMetric { default sampling rate }`() {
        // Given
        testedDispatcher = DefaultUISlownessMetricDispatcher(
            config = fakeSlowFramesConfiguration,
            internalLogger = mockInternalLogger
        )
        testedDispatcher.onViewCreated(fakeViewId)

        // When
        testedDispatcher.sendMetric(fakeViewId, fakeViewDurationNs)

        // Then
        verify(mockInternalLogger).logMetric(
            messageBuilder = any(),
            additionalProperties = any(),
            samplingRate = eq(0.75f),
            creationSampleRate = eq(null)
        )
    }

    companion object {
        @Suppress("UNCHECKED_CAST", "SameParameterValue")
        private fun Map<String, Any?>.nestedValue(vararg keys: String): Any? {
            var targetMap = this
            for (key in keys.slice(0 until keys.size - 1)) {
                targetMap = targetMap[key] as Map<String, Any>
            }

            return targetMap[keys.last()]
        }
    }
}
