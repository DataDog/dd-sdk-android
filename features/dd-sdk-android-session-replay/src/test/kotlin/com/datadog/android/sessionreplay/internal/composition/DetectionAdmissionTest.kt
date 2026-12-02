/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.sessionreplay.internal.composition.DetectionAdmission.Companion.SETTLE_DELAY_NS
import fr.xgouchet.elmyr.annotation.LongForgery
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
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class DetectionAdmissionTest {

    @Mock
    lateinit var mockScheduler: CaptureTaskScheduler

    @Mock
    lateinit var mockRecaptureTrigger: RecaptureTrigger

    private lateinit var testedAdmission: DetectionAdmission

    @BeforeEach
    fun `set up`() {
        whenever(mockScheduler.schedule(any(), any())) doReturn CancellableCaptureWork.NONE
        testedAdmission = DetectionAdmission(mockScheduler, mockRecaptureTrigger, FAKE_MAX_SIZE)
    }

    @Test
    fun `M turn the pixels away W admits() { first capture }`(@LongForgery fakeSignature: Long) {
        // When
        val admitted = testedAdmission.admits(fakeSignature)

        // Then
        assertThat(admitted).isFalse()
    }

    @Test
    fun `M admit the pixels W admits() { second capture of the same pixels }`(@LongForgery fakeSignature: Long) {
        // Given
        testedAdmission.admits(fakeSignature)

        // When
        val admitted = testedAdmission.admits(fakeSignature)

        // Then
        assertThat(admitted).isTrue()
    }

    @Test
    fun `M turn the pixels away W admits() { only other pixels were captured before }`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        testedAdmission.admits(fakeSignature)

        // When
        val admitted = testedAdmission.admits(fakeSignature + 1)

        // Then
        assertThat(admitted).isFalse()
    }

    @Test
    fun `M turn the pixels away again W admits() { more distinct pixels than it holds came since }`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        testedAdmission.admits(fakeSignature)
        testedAdmission.admits(fakeSignature + 1)
        testedAdmission.admits(fakeSignature + 2)

        // When
        val admitted = testedAdmission.admits(fakeSignature)

        // Then
        assertThat(admitted).isFalse()
    }

    @Test
    fun `M request one recapture W scheduled check runs { no snapshot started since }`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        testedAdmission.admits(fakeSignature)
        val tasks = scheduledTasks(1)

        // When
        tasks.single().invoke()

        // Then
        verify(mockRecaptureTrigger).requestRecapture()
    }

    @Test
    fun `M wait again without a recapture W scheduled check runs { a snapshot started since }`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        testedAdmission.admits(fakeSignature)
        val firstCheck = scheduledTasks(1).single()
        testedAdmission.snapshotStarted()

        // When
        firstCheck.invoke()

        // Then
        verifyNoInteractions(mockRecaptureTrigger)
        scheduledTasks(2).last().invoke()
        verify(mockRecaptureTrigger).requestRecapture()
    }

    @Test
    fun `M check once W admits() { several captures were turned away }`(@LongForgery fakeSignature: Long) {
        // When
        testedAdmission.admits(fakeSignature)
        testedAdmission.admits(fakeSignature + 1)

        // Then
        scheduledTasks(1)
    }

    @Test
    fun `M not check W admits() { the pixels were admitted }`(@LongForgery fakeSignature: Long) {
        // Given
        testedAdmission.admits(fakeSignature)
        testedAdmission.admits(fakeSignature)

        // Then
        scheduledTasks(1)
    }

    @Test
    fun `M check again W admits() { the recapture was requested }`(@LongForgery fakeSignature: Long) {
        // Given
        testedAdmission.admits(fakeSignature)
        scheduledTasks(1).single().invoke()

        // When
        testedAdmission.admits(fakeSignature + 1)

        // Then
        scheduledTasks(2)
    }

    private fun scheduledTasks(count: Int): List<() -> Unit> {
        val captor = argumentCaptor<() -> Unit>()
        verify(mockScheduler, times(count)).schedule(eq(SETTLE_DELAY_NS), captor.capture())
        return captor.allValues
    }

    private companion object {
        const val FAKE_MAX_SIZE = 2
    }
}
