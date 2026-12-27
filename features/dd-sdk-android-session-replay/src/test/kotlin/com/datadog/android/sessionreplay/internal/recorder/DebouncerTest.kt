/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder

import android.os.Handler
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.internal.time.TimeProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class DebouncerTest {
    @Mock lateinit var mockHandler: Handler

    @Mock lateinit var mockSdkCore: FeatureSdkCore

    @Mock lateinit var mockTimeProvider: TimeProvider

    @Mock lateinit var mockTimeBank: TimeBank

    private lateinit var testedDebouncer: Debouncer
    private var fakeClockMs = 0L
    private val fakeScheduledCallbacks = mutableListOf<Pair<Long, Runnable>>()
    private val fakeScheduledCapture: Runnable? get() = fakeScheduledCallbacks.minByOrNull { it.first }?.second
    private val fakeCaptureTimes = mutableListOf<Long>()
    private val fakeCapture = Runnable { fakeCaptureTimes.add(fakeClockMs) }

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.timeProvider).thenReturn(mockTimeProvider)
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()).thenAnswer { fakeClockMs * 1_000_000L }
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(true)
        whenever(mockHandler.postDelayed(any(), any())).thenAnswer {
            fakeScheduledCallbacks.add((fakeClockMs + it.getArgument<Long>(1)) to it.getArgument<Runnable>(0))
            true
        }
        doAnswer {
            fakeScheduledCallbacks.clear()
            null
        }.whenever(mockHandler).removeCallbacksAndMessages(null)
        doAnswer {
            val callback = it.getArgument<Runnable>(0)
            fakeScheduledCallbacks.removeAll { pending -> pending.second === callback }
            null
        }.whenever(mockHandler).removeCallbacks(any())
        testedDebouncer = newDebouncer()
    }

    @ParameterizedTest
    @CsvSource("true, 50", "false, 100")
    fun `M select default capture budget W debounce {adaptive scheduling enabled or disabled}`(
        fakeSchedulingEnabled: Boolean,
        fakeBudgetMsPerSecond: Long
    ) {
        // Given
        testedDebouncer = Debouncer(
            handler = mockHandler,
            maxRecordDelayInNs = 0L,
            sdkCore = mockSdkCore,
            dynamicOptimizationEnabled = true,
            adaptiveCaptureSchedulingEnabled = fakeSchedulingEnabled
        )
        val fakeCaptureDurationMs = 2 * fakeBudgetMsPerSecond
        testedDebouncer.debounce({
            fakeCapture.run()
            fakeClockMs += fakeCaptureDurationMs
        })
        advanceTo(fakeCaptureDurationMs)

        // When: spending twice the initial budget requires one second of replenishment.
        testedDebouncer.debounce(fakeCapture)
        advanceTo(999L)
        testedDebouncer.debounce(fakeCapture)
        advanceTo(999L)

        // Then
        assertThat(fakeCaptureTimes).containsExactly(0L)
        fakeClockMs = 1_000L
        testedDebouncer.debounce(fakeCapture)
        advanceTo(1_000L)
        assertThat(fakeCaptureTimes).containsExactly(0L, 1_000L)
    }

    @Test
    fun `M capture despite continuous draws W debounce {one pending callback}`() {
        // When
        for (fakeDrawTime in 0L..320L step 16) {
            advanceTo(fakeDrawTime)
            testedDebouncer.debounce(fakeCapture)
        }

        // Then
        assertThat(fakeCaptureTimes).containsExactly(64L, 128L, 192L, 256L, 320L)
    }

    @Test
    fun `M post traversal after drawing W debounce {minimum interval elapsed}`() {
        // Given
        testedDebouncer.debounce(fakeCapture)
        advanceTo(500L)

        // When
        testedDebouncer.debounce(fakeCapture)

        // Then
        assertThat(fakeCaptureTimes).containsExactly(64L)
        advanceTo(500L)
        assertThat(fakeCaptureTimes).containsExactly(64L, 500L)
    }

    @Test
    fun `M retain final update W debounce {budget recovers without more draws}`() {
        // Given
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(false)
        whenever(mockTimeBank.timeUntilAvailableInNs()).thenReturn(800_000_000L)
        testedDebouncer.debounce(fakeCapture)
        advanceTo(64L)
        assertThat(fakeCaptureTimes).isEmpty()

        // When
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(true)
        advanceTo(864L)

        // Then
        assertThat(fakeCaptureTimes).containsExactly(864L)
        assertThat(fakeScheduledCapture).isNull()
        verify(mockTimeBank, times(2)).updateAndCheck(any())
    }

    @Test
    fun `M capture latest update W debounce {budget retry already pending}`() {
        // Given
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(false)
        whenever(mockTimeBank.timeUntilAvailableInNs()).thenReturn(800_000_000L)
        testedDebouncer.debounce({ error("Superseded capture must not run") })
        advanceTo(500L)

        // When
        testedDebouncer.debounce(fakeCapture)
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(true)
        advanceTo(864L)

        // Then
        assertThat(fakeCaptureTimes).containsExactly(864L)
    }

    @Test
    fun `M capture navigation promptly W debounce {forced with pending budget debt}`() {
        // Given
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(false)
        whenever(mockTimeBank.timeUntilAvailableInNs()).thenReturn(800_000_000L)
        testedDebouncer.debounce(fakeCapture)
        advanceTo(100L)

        // When
        testedDebouncer.debounce(fakeCapture, force = true)
        advanceTo(100L)

        // Then
        assertThat(fakeCaptureTimes).containsExactly(100L)
        assertThat(fakeScheduledCapture).isNull()
        verify(mockTimeBank).consume(0L)
    }

    @Test
    fun `M cancel pending retry W cancel {already dispatched callback}`() {
        // Given
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(false)
        testedDebouncer.debounce(fakeCapture)
        advanceTo(64L)
        val fakeOldCallback = fakeScheduledCapture!!

        // When
        testedDebouncer.cancel()
        fakeOldCallback.run()
        advanceTo(5_000L)

        // Then
        assertThat(fakeCaptureTimes).isEmpty()
        assertThat(fakeScheduledCapture).isNull()
    }

    @Test
    fun `M stop retrying W capture {listener stopped or windows disappeared}`() {
        // Given
        testedDebouncer.debounce({ testedDebouncer.cancel() }, force = true)

        // When
        advanceTo(1_000L)

        // Then
        assertThat(fakeScheduledCapture).isNull()
    }

    @Test
    fun `M avoid busy retries W debounce {budget delay rounds to zero}`() {
        // Given
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(false)
        whenever(mockTimeBank.timeUntilAvailableInNs()).thenReturn(0L)
        testedDebouncer.debounce(fakeCapture)

        // When
        advanceTo(640L)

        // Then
        verify(mockTimeBank, times(10)).updateAndCheck(any())
    }

    @Test
    fun `M charge execution time W debounce {dynamic optimization enabled}`() {
        // Given
        testedDebouncer.debounce({ fakeClockMs += 20L })

        // When
        advanceTo(100L)

        // Then
        verify(mockTimeBank).consume(20_000_000L)
    }

    @Test
    fun `M ignore budget W debounce {dynamic optimization disabled}`() {
        // Given
        testedDebouncer = newDebouncer(dynamicOptimizationEnabled = false)
        testedDebouncer.debounce(fakeCapture)

        // When
        advanceTo(64L)

        // Then
        assertThat(fakeCaptureTimes).containsExactly(64L)
        verifyNoInteractions(mockTimeBank)
    }

    @Test
    fun `M keep synchronous legacy cadence W debounce {opt-in omitted}`() {
        // Given
        testedDebouncer = Debouncer(
            mockHandler,
            sdkCore = mockSdkCore,
            timeBank = mockTimeBank,
            dynamicOptimizationEnabled = false
        )
        testedDebouncer.debounce(fakeCapture)
        fakeClockMs = 32L
        testedDebouncer.debounce(fakeCapture)

        // When: the delayed callback is still pending, but the original threshold is reached.
        fakeClockMs = 64L
        testedDebouncer.debounce(fakeCapture)

        // Then: flag-off keeps the original in-draw capture and cancellation behavior.
        assertThat(fakeCaptureTimes).containsExactly(64L)
        assertThat(fakeScheduledCapture).isNull()
        verifyNoInteractions(mockTimeBank)
    }

    @Test
    fun `M keep legacy budget rejection W debounce {opt-in omitted}`() {
        // Given
        testedDebouncer = Debouncer(
            mockHandler,
            sdkCore = mockSdkCore,
            timeBank = mockTimeBank,
            dynamicOptimizationEnabled = true
        )
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(false)
        testedDebouncer.debounce(fakeCapture)

        // When
        advanceTo(1_000L)

        // Then: no new retry behavior for other users.
        assertThat(fakeCaptureTimes).isEmpty()
        assertThat(fakeScheduledCapture).isNull()
        verify(mockTimeBank, times(1)).updateAndCheck(any())
    }

    @Test
    fun `M cancel legacy pending work W cancel {opt-in omitted}`() {
        // Given
        testedDebouncer = Debouncer(
            mockHandler,
            sdkCore = mockSdkCore,
            timeBank = mockTimeBank,
            dynamicOptimizationEnabled = false
        )
        testedDebouncer.debounce(fakeCapture)

        // When
        testedDebouncer.cancel()
        advanceTo(64L)

        // Then
        assertThat(fakeCaptureTimes).isEmpty()
    }

    @Test
    fun `M retain an image retry across budget denial W retryCapture { legacy scheduling }`() {
        // Given
        testedDebouncer = Debouncer(
            mockHandler,
            sdkCore = mockSdkCore,
            dynamicOptimizationEnabled = true,
            timeBank = mockTimeBank
        )
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(false, true)
        whenever(mockTimeBank.timeUntilAvailableInNs()).thenReturn(128_000_000L)

        // When
        testedDebouncer.retryCapture(fakeCapture)
        advanceTo(127L)

        // Then
        assertThat(fakeCaptureTimes).isEmpty()
        advanceTo(128L)
        assertThat(fakeCaptureTimes).containsExactly(128L)
        assertThat(fakeScheduledCapture).isNull()
    }

    @Test
    fun `M cancel a worker request before UI dispatch W dispatchCaptureRequest and cancel`() {
        // Given
        testedDebouncer.dispatchCaptureRequest(fakeCapture)

        // When
        testedDebouncer.cancel()
        advanceTo(64L)

        // Then
        assertThat(fakeCaptureTimes).isEmpty()
        assertThat(fakeScheduledCapture).isNull()
    }

    @Test
    fun `M retain a worker retry W dispatchCaptureRequest and debounce { later draw is budget denied }`() {
        // Given
        testedDebouncer = Debouncer(
            mockHandler,
            sdkCore = mockSdkCore,
            dynamicOptimizationEnabled = true,
            timeBank = mockTimeBank
        )
        whenever(mockTimeBank.updateAndCheck(any())).thenReturn(false, true)
        whenever(mockTimeBank.timeUntilAvailableInNs()).thenReturn(128_000_000L)
        testedDebouncer.dispatchCaptureRequest(Runnable { testedDebouncer.retryCapture(fakeCapture) })
        advanceTo(32L)

        // When
        testedDebouncer.debounce(fakeCapture)
        advanceTo(191L)

        // Then
        assertThat(fakeCaptureTimes).isEmpty()
        advanceTo(192L)
        assertThat(fakeCaptureTimes).containsExactly(192L)
        assertThat(fakeScheduledCallbacks).isEmpty()
        verify(mockTimeBank, times(2)).updateAndCheck(any())
    }

    @Test
    fun `M coalesce worker requests W dispatchCaptureRequest { an earlier request is still posted }`() {
        // Given
        testedDebouncer.dispatchCaptureRequest(fakeCapture)
        advanceTo(32L)

        // When
        testedDebouncer.dispatchCaptureRequest(fakeCapture)
        advanceTo(95L)

        // Then
        assertThat(fakeCaptureTimes).isEmpty()
        advanceTo(96L)
        assertThat(fakeCaptureTimes).containsExactly(96L)
        assertThat(fakeScheduledCallbacks).isEmpty()
    }

    private fun newDebouncer(dynamicOptimizationEnabled: Boolean = true) = Debouncer(
        mockHandler,
        sdkCore = mockSdkCore,
        timeBank = mockTimeBank,
        dynamicOptimizationEnabled = dynamicOptimizationEnabled,
        adaptiveCaptureSchedulingEnabled = true
    )

    private fun advanceTo(targetMs: Long) {
        while (fakeScheduledCallbacks.isNotEmpty()) {
            val next = checkNotNull(fakeScheduledCallbacks.minByOrNull { it.first })
            if (next.first > targetMs) break
            fakeScheduledCallbacks.remove(next)
            fakeClockMs = maxOf(fakeClockMs, next.first)
            next.second.run()
        }
        fakeClockMs = maxOf(fakeClockMs, targetMs)
    }
}
