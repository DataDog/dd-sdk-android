/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.sessionreplay.internal.composition.DetectionAdmission.Companion.DEFAULT_MIN_SIZE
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
import org.mockito.kotlin.doAnswer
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
        testedAdmission.snapshotStarted(FAKE_MAX_SIZE)
    }

    @Test
    fun `M admit the pixels W admits() { an earlier snapshot had the same pixels }`(@LongForgery fakeSignature: Long) {
        // Given
        testedAdmission.admits(fakeSignature)
        testedAdmission.snapshotStarted(FAKE_MAX_SIZE)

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
        testedAdmission.snapshotStarted(FAKE_MAX_SIZE)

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
        testedAdmission.snapshotStarted(1)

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
        testedAdmission.snapshotStarted(FAKE_MAX_SIZE)

        // When
        testedAdmission.admits(fakeSignature)

        // Then
        scheduledTasks(1)
    }

    @Test
    fun `M admit stable pixels and stop recapturing W snapshotStarted + admits { exceeds initial capacity }`() {
        // Given
        testedAdmission = DetectionAdmission(mockScheduler, mockRecaptureTrigger)
        val fakeCaptureCount = DEFAULT_MIN_SIZE + 1
        val checks = ArrayDeque<() -> Unit>()
        whenever(mockScheduler.schedule(any(), any())) doAnswer {
            checks.addLast(it.getArgument(1))
            CancellableCaptureWork.NONE
        }

        // When
        val admittedCounts = (0 until 6).map { _ ->
            testedAdmission.snapshotStarted(fakeCaptureCount)
            val admitted = (0 until fakeCaptureCount).count { testedAdmission.admits(it.toLong()) }
            while (checks.isNotEmpty()) checks.removeFirst().invoke()
            admitted
        }

        // Then
        assertThat(admittedCounts).containsExactly(0, 501, 501, 501, 501, 501)
        verify(mockRecaptureTrigger).requestRecapture()
        scheduledTasks(1)
    }

    @Test
    fun `M release excess history W snapshotStarted + admits { a smaller snapshot follows }`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        testedAdmission.snapshotStarted(FAKE_MAX_SIZE + 1)
        repeat(FAKE_MAX_SIZE + 1) { testedAdmission.admits(fakeSignature + it) }

        // When
        testedAdmission.snapshotStarted(0)
        val admitted = testedAdmission.admits(fakeSignature)

        // Then
        assertThat(admitted).isFalse()
    }

    @Test
    fun `M wait for stable pixels W snapshotStarted + admits { changing snapshots exceed initial capacity }`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val fakeCaptureCount = FAKE_MAX_SIZE + 1
        testedAdmission.snapshotStarted(fakeCaptureCount)
        repeat(fakeCaptureCount) { testedAdmission.admits(fakeSignature + it) }

        // When
        val admittedCounts = (1..6).map { round ->
            testedAdmission.snapshotStarted(fakeCaptureCount)
            val admitted = (0 until fakeCaptureCount).count {
                testedAdmission.admits(fakeSignature + round * fakeCaptureCount + it)
            }
            scheduledTasks(round).last().invoke()
            admitted
        }

        // Then
        assertThat(admittedCounts).containsOnly(0)
        verifyNoInteractions(mockRecaptureTrigger)
        scheduledTasks(7).last().invoke()
        verify(mockRecaptureTrigger).requestRecapture()
        testedAdmission.snapshotStarted(fakeCaptureCount)
        val stable = (0 until fakeCaptureCount).map {
            testedAdmission.admits(fakeSignature + 6 * fakeCaptureCount + it)
        }
        assertThat(stable).containsOnly(true)
        scheduledTasks(7)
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

    @Test
    fun `M defer changing duplicate pixels W snapshotStarted + admits { no earlier snapshot matches }`(
        @LongForgery fakeSignature: Long
    ) {
        // When
        val admitted = (0 until 3).flatMap { round ->
            testedAdmission.snapshotStarted(2)
            List(2) { testedAdmission.admits(fakeSignature + round) }
        }

        // Then
        assertThat(admitted).containsOnly(false)
        scheduledTasks(1)
    }

    @Test
    fun `M admit every duplicate W admits { an earlier snapshot had the same pixels }`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        testedAdmission.admits(fakeSignature)
        testedAdmission.snapshotStarted(2)

        // When
        val admitted = List(2) { testedAdmission.admits(fakeSignature) }

        // Then
        assertThat(admitted).containsOnly(true)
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
