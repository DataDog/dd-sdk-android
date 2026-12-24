/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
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
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class InFlightDetectionsTest {

    @Mock
    lateinit var mockLeader: InFlightDetections.Follower

    @Mock
    lateinit var mockFollower: InFlightDetections.Follower

    @Mock
    lateinit var mockOtherFollower: InFlightDetections.Follower

    @Mock
    lateinit var mockScheduler: CaptureTaskScheduler

    @Volatile
    private var fakeNowNs = 0L
    private val fakeScheduledTasks = ConcurrentLinkedQueue<Pair<Long, () -> Unit>>()

    private lateinit var testedDetections: InFlightDetections

    @BeforeEach
    fun `set up`() {
        whenever(mockScheduler.schedule(any(), any())) doAnswer {
            fakeScheduledTasks.add((fakeNowNs + it.getArgument<Long>(0)) to it.getArgument<() -> Unit>(1))
            CancellableCaptureWork.NONE
        }
        testedDetections = InFlightDetections(CaptureTimeProvider { fakeNowNs }, mockScheduler, FAKE_MAX_AGE_NS)
    }

    @Test
    fun `M follow the running detection W join() { same signature }`(@LongForgery fakeSignature: Long) {
        // Given
        val leading = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads

        // When
        val joined = testedDetections.join(fakeSignature, mockFollower)

        // Then
        val following = joined as InFlightDetections.Joined.Follows
        assertThat(following.detection).isSameAs(leading.detection)
    }

    @Test
    fun `M lead W join() { another signature runs }`(@LongForgery fakeSignature: Long) {
        // Given
        testedDetections.join(fakeSignature, mockLeader)

        // When
        val joined = testedDetections.join(fakeSignature + 1, mockFollower)

        // Then
        assertThat(joined).isInstanceOf(InFlightDetections.Joined.Leads::class.java)
    }

    @Test
    fun `M tell the followers the resource or its absence and not the leader W end()`(
        @LongForgery fakeSignature: Long,
        forge: Forge
    ) {
        // Given
        val fakeResourceId = forge.aNullable { anAlphabeticalString() }
        val leading = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        testedDetections.join(fakeSignature, mockFollower)
        testedDetections.join(fakeSignature, mockOtherFollower)

        // When
        leading.detection.end(fakeResourceId)

        // Then
        verify(mockFollower).onEnded(fakeResourceId)
        verify(mockOtherFollower).onEnded(fakeResourceId)
        verifyNoInteractions(mockLeader)
    }

    @Test
    fun `M tell the followers once W end() twice`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String,
        @StringForgery fakeOtherResourceId: String
    ) {
        // Given
        val leading = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        testedDetections.join(fakeSignature, mockFollower)

        // When
        leading.detection.end(fakeResourceId)
        leading.detection.end(fakeOtherResourceId)

        // Then
        verify(mockFollower).onEnded(fakeResourceId)
        verifyNoMoreInteractions(mockFollower)
    }

    @Test
    fun `M not tell a capture that stopped waiting W unfollow() + end()`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val leading = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        val following = testedDetections.join(fakeSignature, mockFollower) as InFlightDetections.Joined.Follows
        testedDetections.join(fakeSignature, mockOtherFollower)

        // When
        following.detection.unfollow(mockFollower)
        leading.detection.end(fakeResourceId)

        // Then
        verifyNoInteractions(mockFollower)
        verify(mockOtherFollower).onEnded(fakeResourceId)
    }

    @Test
    fun `M lead again W join() { the running detection ended }`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val first = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        first.detection.end(fakeResourceId)

        // When
        val joined = testedDetections.join(fakeSignature, mockFollower)

        // Then
        val leading = joined as InFlightDetections.Joined.Leads
        assertThat(leading.detection).isNotSameAs(first.detection)
        verifyNoInteractions(mockFollower)
    }

    @Test
    fun `M lead a new detection W join() { the running one is older than the limit }`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val lost = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        fakeNowNs += FAKE_MAX_AGE_NS + 1

        // When
        val joined = testedDetections.join(fakeSignature, mockFollower)

        // Then
        val leading = joined as InFlightDetections.Joined.Leads
        assertThat(leading.detection).isNotSameAs(lost.detection)
    }

    @Test
    fun `M follow the replacement W end() + join() { after cleanup and a late result }`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val lost = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        testedDetections.join(fakeSignature, mockFollower)
        fakeNowNs += FAKE_MAX_AGE_NS + 1
        runScheduledTasks()
        val replacement = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads

        // When
        lost.detection.end(fakeResourceId)
        val joined = testedDetections.join(fakeSignature, mockOtherFollower)

        // Then
        val following = joined as InFlightDetections.Joined.Follows
        assertThat(following.detection).isSameAs(replacement.detection)
        verify(mockFollower).onEnded(fakeResourceId)
        verifyNoMoreInteractions(mockFollower)
        verifyNoInteractions(mockOtherFollower)
    }

    @Test
    fun `M retain the fresh replacement W runScheduledTasks() { the previous detection ended }`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val first = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        first.detection.end(fakeResourceId)
        fakeNowNs += FAKE_MAX_AGE_NS / 2
        val replacement = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads

        // When
        fakeNowNs = FAKE_MAX_AGE_NS
        runScheduledTasks()
        val joined = testedDetections.join(fakeSignature, mockFollower)

        // Then
        assertThat((joined as InFlightDetections.Joined.Follows).detection).isSameAs(replacement.detection)
        assertThat(testedDetections.size).isEqualTo(1)
    }

    @Test
    fun `M discard lost detections W runScheduledTasks() { their signatures never recur }`(
        @LongForgery fakeSignature: Long
    ) {
        repeat(3) { round ->
            // Given
            repeat(16) { testedDetections.join(fakeSignature + round * 16 + it, mockLeader) }

            // When
            fakeNowNs += FAKE_MAX_AGE_NS - 1
            runScheduledTasks()
            val retainedBeforeDeadline = testedDetections.size
            fakeNowNs++
            runScheduledTasks()

            // Then
            assertThat(retainedBeforeDeadline).isEqualTo(16)
            assertThat(testedDetections.size).isZero()
            assertThat(fakeScheduledTasks).isEmpty()
            verifyNoInteractions(mockLeader)
        }
    }

    @Test
    fun `M bound entries and cleanup work W join() { distinct detections never end }`() {
        // When
        repeat(20_000) { testedDetections.join(it.toLong(), mockLeader) }

        // Then
        assertThat(testedDetections.size).isEqualTo(MAX_RUNNING_DETECTIONS)
        assertThat(fakeScheduledTasks).hasSize(1)
        verifyNoInteractions(mockLeader)
    }

    @Test
    fun `M bound cleanup work W join() + end() { detections finish before cleanup }`() {
        // When
        repeat(20_000) {
            val leading = testedDetections.join(it.toLong(), mockLeader) as InFlightDetections.Joined.Leads
            leading.detection.end(null)
        }

        // Then
        assertThat(testedDetections.size).isZero()
        assertThat(fakeScheduledTasks).hasSize(1)
        fakeNowNs = FAKE_MAX_AGE_NS
        runScheduledTasks()
        assertThat(fakeScheduledTasks).isEmpty()
    }

    @Test
    fun `M preserve existing sharing W join() + end() { registry full }`(
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val leading = testedDetections.join(0L, mockLeader) as InFlightDetections.Joined.Leads
        repeat(MAX_RUNNING_DETECTIONS - 1) { testedDetections.join(it + 1L, mockLeader) }

        // When
        val overflow = testedDetections.join(MAX_RUNNING_DETECTIONS.toLong(), mockLeader)
        val following = testedDetections.join(0L, mockFollower) as InFlightDetections.Joined.Follows
        leading.detection.end(fakeResourceId)
        (overflow as InFlightDetections.Joined.Leads).detection.end(fakeResourceId)

        // Then
        assertThat(following.detection).isSameAs(leading.detection)
        assertThat(testedDetections.size).isEqualTo(MAX_RUNNING_DETECTIONS - 1)
        assertThat(fakeScheduledTasks).hasSize(1)
        verify(mockFollower).onEnded(fakeResourceId)
        verifyNoInteractions(mockLeader)
    }

    @Test
    fun `M preserve a tracked replacement W end() { an unlisted detection ends late }`(
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val active = (0 until MAX_RUNNING_DETECTIONS).map {
            testedDetections.join(it.toLong(), mockLeader) as InFlightDetections.Joined.Leads
        }
        val overflowSignature = MAX_RUNNING_DETECTIONS.toLong()
        val overflow = testedDetections.join(overflowSignature, mockLeader) as InFlightDetections.Joined.Leads
        active.first().detection.end(null)
        val replacement = testedDetections.join(overflowSignature, mockLeader) as InFlightDetections.Joined.Leads
        testedDetections.join(overflowSignature, mockFollower)

        // When
        overflow.detection.end(fakeResourceId)
        val following = testedDetections.join(overflowSignature, mockOtherFollower) as InFlightDetections.Joined.Follows
        replacement.detection.end(fakeResourceId)

        // Then
        assertThat(following.detection).isSameAs(replacement.detection)
        verify(mockFollower).onEnded(fakeResourceId)
        verify(mockOtherFollower).onEnded(fakeResourceId)
        verifyNoMoreInteractions(mockFollower, mockOtherFollower)
    }

    @Test
    fun `M complete followers W join() + end() { fixed order cycles exceed capacity by one }`(
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fakeCompletions = AtomicInteger()
        val fakeFollower = InFlightDetections.Follower { fakeCompletions.incrementAndGet() }

        // When
        repeat(3) {
            val active = (0..MAX_RUNNING_DETECTIONS).map { signature ->
                testedDetections.join(signature.toLong(), fakeFollower) as InFlightDetections.Joined.Leads
            }.toMutableList()
            (0..MAX_RUNNING_DETECTIONS).forEach { signature ->
                val joined = testedDetections.join(signature.toLong(), fakeFollower)
                if (joined is InFlightDetections.Joined.Leads) active += joined
                assertThat(testedDetections.size).isLessThanOrEqualTo(MAX_RUNNING_DETECTIONS)
            }
            active.forEach { leading -> leading.detection.end(fakeResourceId) }
        }
        fakeNowNs = FAKE_MAX_AGE_NS
        runScheduledTasks()

        // Then
        assertThat(fakeCompletions.get()).isEqualTo(3 * MAX_RUNNING_DETECTIONS)
        assertThat(testedDetections.size).isZero()
        assertThat(fakeScheduledTasks).isEmpty()
    }

    @Test
    fun `M expire each batch on time W runScheduledTasks() { newer detections remain }`() {
        // Given
        repeat(MAX_RUNNING_DETECTIONS) { testedDetections.join(it.toLong(), mockLeader) }
        fakeNowNs = FAKE_MAX_AGE_NS / 2
        (testedDetections.join(0L, mockLeader) as InFlightDetections.Joined.Follows).detection.end(null)
        testedDetections.join(MAX_RUNNING_DETECTIONS.toLong(), mockLeader)

        // When
        fakeNowNs = FAKE_MAX_AGE_NS
        runScheduledTasks()
        val remainingAfterFirstDeadline = testedDetections.size
        val nextDeadline = fakeScheduledTasks.single().first
        fakeNowNs += FAKE_MAX_AGE_NS / 2
        runScheduledTasks()

        // Then
        assertThat(remainingAfterFirstDeadline).isEqualTo(1)
        assertThat(nextDeadline).isEqualTo(FAKE_MAX_AGE_NS + FAKE_MAX_AGE_NS / 2)
        assertThat(testedDetections.size).isZero()
        assertThat(fakeScheduledTasks).isEmpty()
    }

    @Test
    fun `M stay bounded W join() { cleanup submission races shutdown and is dropped }`() {
        // Given
        val fakeExecutor = Executors.newSingleThreadExecutor()
        val fakeSubmissionEntered = CountDownLatch(1)
        val fakeReleaseSubmission = CountDownLatch(1)
        val fakeSubmissions = AtomicInteger()
        doAnswer {
            if (fakeSubmissions.incrementAndGet() == 1) {
                fakeSubmissionEntered.countDown()
                assertThat(fakeReleaseSubmission.await(30, TimeUnit.SECONDS)).isTrue()
            }
            CancellableCaptureWork.NONE
        }.whenever(mockScheduler).schedule(any(), any())

        // When
        try {
            val first = fakeExecutor.submit { testedDetections.join(-1L, mockLeader) }
            assertThat(fakeSubmissionEntered.await(30, TimeUnit.SECONDS)).isTrue()
            repeat(20_000) { testedDetections.join(it.toLong(), mockLeader) }
            fakeReleaseSubmission.countDown()
            first.get(30, TimeUnit.SECONDS)
        } finally {
            fakeReleaseSubmission.countDown()
            fakeExecutor.shutdownNow()
            assertThat(fakeExecutor.awaitTermination(30, TimeUnit.SECONDS)).isTrue()
        }

        // Then
        assertThat(testedDetections.size).isEqualTo(MAX_RUNNING_DETECTIONS)
        verify(mockScheduler).schedule(eq(FAKE_MAX_AGE_NS), any())
        assertThat(fakeScheduledTasks).isEmpty()
    }

    @Test
    fun `M share one detection W join() concurrently { same signature }`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fakeExecutor = Executors.newFixedThreadPool(4)
        val joined = ConcurrentLinkedQueue<InFlightDetections.Joined>()
        val fakeCompletions = AtomicInteger()
        val fakeFollower = InFlightDetections.Follower { fakeCompletions.incrementAndGet() }

        // When
        try {
            runConcurrently(
                fakeExecutor,
                List(4) {
                    { joined.add(testedDetections.join(fakeSignature, fakeFollower)) }
                }
            )
            val leading = joined.filterIsInstance<InFlightDetections.Joined.Leads>().single()
            runConcurrently(fakeExecutor, List(4) { { leading.detection.end(fakeResourceId) } })
        } finally {
            fakeExecutor.shutdownNow()
            assertThat(fakeExecutor.awaitTermination(30, TimeUnit.SECONDS)).isTrue()
        }

        // Then
        assertThat(joined.filterIsInstance<InFlightDetections.Joined.Follows>()).hasSize(3)
        assertThat(fakeCompletions.get()).isEqualTo(3)
        assertThat(testedDetections.size).isZero()
        assertThat(fakeScheduledTasks).hasSize(1)
    }

    @Test
    fun `M stay bounded W join() concurrently { distinct signatures }`() {
        // Given
        val fakeExecutor = Executors.newFixedThreadPool(4)

        // When
        try {
            runConcurrently(
                fakeExecutor,
                List(4) { worker ->
                    {
                        repeat(1_000) { index ->
                            testedDetections.join((worker * 1_000 + index).toLong(), mockLeader)
                            assertThat(testedDetections.size).isLessThanOrEqualTo(MAX_RUNNING_DETECTIONS)
                            assertThat(fakeScheduledTasks.size).isLessThanOrEqualTo(1)
                        }
                    }
                }
            )
        } finally {
            fakeExecutor.shutdownNow()
            assertThat(fakeExecutor.awaitTermination(30, TimeUnit.SECONDS)).isTrue()
        }

        // Then
        assertThat(testedDetections.size).isEqualTo(MAX_RUNNING_DETECTIONS)
        assertThat(fakeScheduledTasks).hasSize(1)
    }

    @Test
    fun `M preserve replacements W join() + end() + runScheduledTasks() concurrently`(
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val fakeExecutor = Executors.newFixedThreadPool(3)

        // When
        try {
            repeat(100) {
                val lost = testedDetections.join(0L, mockLeader) as InFlightDetections.Joined.Leads
                testedDetections.join(0L, mockFollower)
                fakeNowNs += FAKE_MAX_AGE_NS
                runConcurrently(
                    fakeExecutor,
                    listOf(
                        { lost.detection.end(fakeResourceId) },
                        { runScheduledTasks() },
                        { testedDetections.join(0L, mockLeader) }
                    )
                )
                val following = testedDetections.join(0L, mockOtherFollower) as InFlightDetections.Joined.Follows
                following.detection.end(fakeResourceId)
                assertThat(testedDetections.size).isZero()
                assertThat(fakeScheduledTasks.size).isLessThanOrEqualTo(1)
            }
        } finally {
            fakeExecutor.shutdownNow()
            assertThat(fakeExecutor.awaitTermination(30, TimeUnit.SECONDS)).isTrue()
        }

        // Then
        verify(mockFollower, times(100)).onEnded(fakeResourceId)
        verify(mockOtherFollower, times(100)).onEnded(fakeResourceId)
        verifyNoMoreInteractions(mockFollower, mockOtherFollower)
    }

    private fun runConcurrently(executor: ExecutorService, actions: List<() -> Unit>) {
        val barrier = CyclicBarrier(actions.size)
        val futures = actions.map { action ->
            executor.submit {
                barrier.await(30, TimeUnit.SECONDS)
                action()
            }
        }
        futures.forEach { it.get(30, TimeUnit.SECONDS) }
    }

    private fun runScheduledTasks() {
        val tasks = fakeScheduledTasks.filter { it.first <= fakeNowNs }
        fakeScheduledTasks.removeAll(tasks.toSet())
        tasks.forEach { it.second() }
    }

    private companion object {
        const val FAKE_MAX_AGE_NS = 1_000_000L
        const val MAX_RUNNING_DETECTIONS = 200
    }
}
