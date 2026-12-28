/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@ExtendWith(MockitoExtension::class)
internal class ImageWorkExecutorTest {
    @Mock
    lateinit var mockDelegate: ExecutorService

    @Mock
    lateinit var mockAction: Runnable

    @Mock
    lateinit var mockCancelled: Runnable

    private lateinit var tested: ImageWorkExecutor

    @BeforeEach
    fun `set up`() {
        tested = ImageWorkExecutor(mockDelegate)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M unlink submission before releasing admission W close + shutdownNow { submission in flight }`(
        shutdown: Boolean,
        @Mock mockPool: ThreadPoolExecutor
    ) {
        // Given
        tested = ImageWorkExecutor(mockPool)
        val owner = tested.owner()
        val reservations = List(64) { requireNotNull(owner.reserve()) }
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val submitting = Executors.newSingleThreadExecutor()
        var task: Runnable? = null
        whenever(mockPool.execute(any())) doAnswer {
            task = it.getArgument(0)
            entered.countDown()
            check(resume.await(10, TimeUnit.SECONDS))
            if (shutdown) throw RejectedExecutionException()
        }
        whenever(mockPool.remove(any())) doAnswer {
            assertThat(tested.owner().reserve()).isNull()
            true
        }
        val future = submitting.submit {
            reservations.first().execute({ mockAction.run() }, { mockCancelled.run() })
        }
        try {
            check(entered.await(10, TimeUnit.SECONDS))

            // When
            owner.close(cancelQueued = true)
            if (shutdown) tested.shutdownNow()

            // Then
            verify(mockCancelled, never()).run()
            assertThat(tested.owner().reserve()).isNull()
        } finally {
            resume.countDown()
            submitting.shutdown()
            check(submitting.awaitTermination(10, TimeUnit.SECONDS))
        }
        if (shutdown) {
            val failure = assertThrows<ExecutionException> { future.get(10, TimeUnit.SECONDS) }
            assertThat(failure.cause).isInstanceOf(RejectedExecutionException::class.java)
        } else {
            future.get(10, TimeUnit.SECONDS)
        }
        verify(mockPool).remove(requireNotNull(task))
        verify(mockCancelled).run()
        requireNotNull(task).run()
        verify(mockAction, never()).run()
        if (!shutdown) {
            val fresh = requireNotNull(tested.owner().reserve())
            fresh.release()
        }
        reservations.drop(1).forEach { it.release() }
    }

    @Test
    fun `M bound buffered metadata and reuse a job W reserveBufferedResource + tryStart + release`() {
        // Given
        tested = ImageWorkExecutor(mockDelegate, maxEncodedBytes = 4096, maxResourceBytes = 8)
        val owner = tested.owner()
        val buffered = List(1024) { requireNotNull(owner.reserveBufferedResource(1)) }
        val jobs = List(64) { requireNotNull(owner.reserve()) }

        // When
        val refused = owner.reserveBufferedResource(1)
        val blocked = buffered.first().tryStart(owner)
        jobs.first().release()
        val started = buffered.first().tryStart(owner)
        val repeated = buffered.first().tryStart(owner)

        // Then
        assertThat(refused).isNull()
        assertThat(blocked).isFalse()
        assertThat(started).isTrue()
        assertThat(repeated).isTrue()
        assertThat(tested.bufferedResourceCount).isEqualTo(1023)
        assertThat(tested.admittedWorkCount).isEqualTo(64)
        assertThat(tested.retainedEncodedBytes).isEqualTo(1024)

        // When
        buffered.forEach {
            it.release()
            it.release()
        }
        jobs.drop(1).forEach { it.release() }

        // Then
        assertThat(tested.bufferedResourceCount).isZero()
        assertThat(tested.admittedWorkCount).isZero()
        assertThat(tested.retainedEncodedBytes).isZero()
        assertThat(buffered.first().tryStart(owner)).isFalse()
        val fresh = requireNotNull(owner.reserveBufferedResource(1))
        fresh.release()
    }

    @Test
    fun `M preserve encoding headroom W reserveBufferedResource + execute + startFromImage`() {
        // Given
        tested = ImageWorkExecutor(mockDelegate, maxEncodedBytes = 16, maxResourceBytes = 8)
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        val owner = tested.owner()
        val buffered = requireNotNull(owner.reserveBufferedResource(8))
        val job = requireNotNull(owner.reserve())

        // When
        val refused = owner.reserveBufferedResource(1)
        job.execute({
            val encoded = requireNotNull(tested.reserveEncodedResource(8, fromImage = true))
            buffered.startFromImage()
            buffered.startFromImage()
            encoded.release()
        }, { mockCancelled.run() })

        // Then
        assertThat(refused).isNull()
        assertThat(tested.bufferedResourceCount).isZero()
        assertThat(tested.retainedEncodedBytes).isEqualTo(8)
        assertThat(tested.admittedWorkCount).isZero()
        buffered.release()
        assertThat(tested.retainedEncodedBytes).isZero()
        verify(mockCancelled, never()).run()
    }

    @Test
    fun `M notify resource waiters once W shutdown + awaitResourceCompletion`(
        @Mock mockResourceReady: Runnable,
        @Mock mockClosedReady: Runnable
    ) {
        // Given
        val owner = tested.owner()
        owner.awaitResourceCompletion(tested.completionVersion) { mockResourceReady.run() }
        tested.owner().awaitCompletion(tested.completionVersion) { mockAction.run() }
        val closed = tested.owner()
        closed.awaitResourceCompletion(tested.completionVersion) { mockClosedReady.run() }
        closed.close()

        // When
        tested.shutdown()
        tested.shutdown()
        owner.awaitResourceCompletion(tested.completionVersion) { mockCancelled.run() }

        // Then
        verify(mockResourceReady).run()
        verify(mockCancelled).run()
        verify(mockAction, never()).run()
        verify(mockClosedReady, never()).run()
    }

    @Test
    fun `M reserve bytes and slots atomically W reserveEncodedResource + release`() {
        // Given
        tested = ImageWorkExecutor(mockDelegate, maxEncodedBytes = 8, maxResourceBytes = 8)
        val owner = tested.owner()
        val first = requireNotNull(owner.reserveEncodedResource(8))
        val version = tested.completionVersion

        // When
        assertThat(owner.reserveEncodedResource(8)).isNull()
        owner.awaitCompletion(version) { mockAction.run() }

        // Then
        assertThat(tested.completionVersion).isEqualTo(version)
        verify(mockAction, never()).run()
        first.release()
        first.release()
        verify(mockAction).run()
        val fresh = requireNotNull(owner.reserveEncodedResource(8))
        fresh.release()
        assertThat(List(64) { owner.reserve() }).doesNotContainNull()
        assertThat(owner.reserve()).isNull()
    }

    @Test
    fun `M park encoding until bytes return W execute + release`() {
        // Given
        tested = ImageWorkExecutor(mockDelegate, maxEncodedBytes = 16, maxResourceBytes = 8)
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        val owner = tested.owner()
        val bytes = mutableListOf<ImageWorkExecutor.EncodedReservation>()
        val done = mutableListOf<() -> Unit>()
        var encodings = 0
        repeat(3) {
            val job = requireNotNull(owner.reserve())
            job.awaitCompletion { completion -> done.add(completion) }
            job.execute({
                encodings++
                bytes.add(requireNotNull(tested.reserveEncodedResource(8, fromImage = true)))
            }, { mockCancelled.run() })
        }
        assertThat(encodings).isEqualTo(2)

        // When
        done.first()()
        owner.awaitCompletion(tested.completionVersion) { mockAction.run() }
        bytes.first().release()
        bytes.first().release()

        // Then
        assertThat(encodings).isEqualTo(3)
        verify(mockAction).run()
        bytes.drop(1).forEach { it.release() }
        done.drop(1).forEach { it() }
        assertThat(owner.hasCapacity()).isTrue()
    }

    @Test
    fun `M allow one valid oversized resource alone W execute + release`() {
        // Given
        tested = ImageWorkExecutor(mockDelegate, maxEncodedBytes = 4, maxResourceBytes = 8)
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        val bytes = mutableListOf<ImageWorkExecutor.EncodedReservation>()
        repeat(2) {
            requireNotNull(tested.owner().reserve()).execute({
                bytes.add(requireNotNull(tested.reserveEncodedResource(8, fromImage = true)))
            }, { mockCancelled.run() })
        }
        assertThat(bytes).hasSize(1)

        // When
        bytes.first().release()

        // Then
        assertThat(bytes).hasSize(2)
        bytes.last().release()
    }

    @Test
    fun `M discard parked work W close { owner stops }`() {
        // Given
        tested = ImageWorkExecutor(mockDelegate, maxEncodedBytes = 8, maxResourceBytes = 8)
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        val bytes = requireNotNull(tested.reserveEncodedResource(8, fromImage = false))
        val owner = tested.owner()
        requireNotNull(owner.reserve()).execute({ mockAction.run() }, { mockCancelled.run() })

        // When
        owner.close(cancelQueued = true)
        bytes.release()

        // Then
        verify(mockCancelled).run()
        verify(mockAction, never()).run()
    }

    @Test
    fun `M drain parked work W shutdown + release`() {
        // Given
        tested = ImageWorkExecutor(mockDelegate, maxEncodedBytes = 8, maxResourceBytes = 8)
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        val bytes = requireNotNull(tested.reserveEncodedResource(8, fromImage = false))
        requireNotNull(tested.owner().reserve()).execute({ mockAction.run() }, { mockCancelled.run() })

        // When
        tested.shutdown()
        verify(mockDelegate, never()).shutdown()
        bytes.release()

        // Then
        verify(mockAction).run()
        verify(mockDelegate).shutdown()
        verify(mockCancelled, never()).run()
    }

    @Test
    fun `M cancel parked work W shutdownNow + release`() {
        // Given
        tested = ImageWorkExecutor(mockDelegate, maxEncodedBytes = 8, maxResourceBytes = 8)
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        val bytes = requireNotNull(tested.reserveEncodedResource(8, fromImage = false))
        requireNotNull(tested.owner().reserve()).execute({ mockAction.run() }, { mockCancelled.run() })

        // When
        tested.shutdownNow()
        bytes.release()

        // Then
        verify(mockAction, never()).run()
        verify(mockCancelled).run()
        verify(mockDelegate).shutdownNow()
    }

    @Test
    fun `M retain slot through downstream completion W execute() + awaitCompletion()`() {
        // Given
        val owner = tested.owner()
        val reservations = List(64) { requireNotNull(owner.reserve()) }
        var complete: () -> Unit = {}
        reservations.first().awaitCompletion { complete = it }
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }

        // When
        reservations.first().execute({ mockAction.run() }, { mockCancelled.run() })

        // Then
        assertThat(owner.hasCapacity()).isFalse()
        assertThat(owner.reserve()).isNull()
        assertThat(tested.completionVersion).isZero()

        // When
        complete()
        complete()

        // Then
        assertThat(owner.hasCapacity()).isTrue()
        assertThat(tested.completionVersion).isEqualTo(1)
    }

    @Test
    fun `M retain slot through worker cleanup W execute() { downstream finishes inline }`() {
        // Given
        val owner = tested.owner()
        val reservations = List(64) { requireNotNull(owner.reserve()) }
        var complete: () -> Unit = {}
        reservations.first().awaitCompletion { complete = it }
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }

        // When
        reservations.first().execute({
            complete()
            assertThat(owner.reserve()).isNull()
        }, { mockCancelled.run() })

        // Then
        assertThat(owner.hasCapacity()).isTrue()
        assertThat(tested.completionVersion).isEqualTo(1)
    }

    @Test
    fun `M release delayed completion on rejection W execute() { executor rejects }`() {
        // Given
        val reservation = requireNotNull(tested.owner().reserve())
        var complete: () -> Unit = {}
        reservation.awaitCompletion { complete = it }
        whenever(mockDelegate.execute(any())) doThrow RejectedExecutionException()

        // When
        assertThrows<RejectedExecutionException> {
            reservation.execute({ mockAction.run() }, {
                complete()
                mockCancelled.run()
            })
        }
        complete()

        // Then
        assertThat(tested.completionVersion).isEqualTo(1)
        verify(mockCancelled).run()
    }

    @Test
    fun `M share a finite budget across owners W reserve()`() {
        // Given
        val first = tested.owner()
        val second = tested.owner()
        val reservations = List(64) { first.reserve() }

        // When
        val refused = second.reserve()
        reservations.first()?.release()
        val admitted = second.reserve()

        // Then
        assertThat(reservations).doesNotContainNull()
        assertThat(refused).isNull()
        assertThat(admitted).isNotNull()
        assertThat(first.reserve()).isNull()
    }

    @Test
    fun `M release once and coalesce wakeups W release()`() {
        // Given
        val owner = tested.owner()
        val reservation = requireNotNull(owner.reserve())
        val version = tested.completionVersion
        repeat(3) { owner.awaitCompletion(version) { mockAction.run() } }

        // When
        reservation.release()
        reservation.release()

        // Then
        verify(mockAction).run()
        assertThat(tested.completionVersion).isEqualTo(version + 1)
    }

    @Test
    fun `M observe completion before registration W awaitCompletion()`() {
        // Given
        val owner = tested.owner()
        val version = tested.completionVersion
        owner.reserve()?.release()

        // When
        owner.awaitCompletion(version) { mockAction.run() }

        // Then
        verify(mockAction).run()
    }

    @Test
    fun `M replace a pending wakeup W awaitCompletion() { earlier completion already observed }`() {
        // Given
        val owner = tested.owner()
        owner.reserve()?.release()
        owner.awaitCompletion(tested.completionVersion) { mockAction.run() }
        val reservation = requireNotNull(owner.reserve())

        // When
        owner.awaitCompletion(0) { mockAction.run() }
        reservation.release()

        // Then
        verify(mockAction).run()
    }

    @Test
    fun `M remove notification and close admission W close()`() {
        // Given
        val owner = tested.owner()
        val reservation = requireNotNull(owner.reserve())
        owner.awaitCompletion(tested.completionVersion) { mockAction.run() }

        // When
        owner.close()
        reservation.release()
        owner.awaitCompletion(0) { mockAction.run() }

        // Then
        verify(mockAction, never()).run()
        assertThat(owner.reserve()).isNull()
        owner.open()
        assertThat(owner.reserve()).isNotNull()
    }

    @Test
    fun `M retain slot through action and release it after failure W execute()`() {
        // Given
        val owner = tested.owner()
        val reservations = List(64) { requireNotNull(owner.reserve()) }
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }

        // When
        assertThrows<IllegalStateException> {
            reservations.first().execute(
                action = {
                    assertThat(owner.reserve()).isNull()
                    error("Action failed")
                },
                onCancelled = { mockCancelled.run() }
            )
        }

        // Then
        assertThat(owner.reserve()).isNotNull()
        verify(mockCancelled, never()).run()
    }

    @Test
    fun `M cancel and release once W execute() { rejection }`() {
        // Given
        val reservation = requireNotNull(tested.owner().reserve())
        whenever(mockDelegate.execute(any())) doThrow RejectedExecutionException("Executor rejected work")

        // When
        assertThrows<RejectedExecutionException> {
            reservation.execute({ mockAction.run() }, { mockCancelled.run() })
        }
        reservation.release()

        // Then
        verify(mockCancelled).run()
        verify(mockAction, never()).run()
        assertThat(tested.completionVersion).isEqualTo(1)
    }

    @Test
    fun `M cancel and restore admission W execute() { submission fails before acceptance }`() {
        // Given
        val owner = tested.owner()
        val reservations = List(64) { requireNotNull(owner.reserve()) }
        val fakeError = OutOfMemoryError()
        whenever(mockDelegate.execute(any())) doThrow fakeError

        // When
        val actualError = assertThrows<OutOfMemoryError> {
            reservations.first().execute({ mockAction.run() }, { mockCancelled.run() })
        }

        // Then
        assertThat(actualError).isSameAs(fakeError)
        verify(mockCancelled).run()
        verify(mockAction, never()).run()
        assertThat(tested.completionVersion).isEqualTo(1)
        val fresh = checkNotNull(owner.reserve())
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        fresh.execute({ mockAction.run() }, { mockCancelled.run() })
        verify(mockAction).run()
        verify(mockCancelled).run()
        assertThat(tested.completionVersion).isEqualTo(2)
    }

    @Test
    fun `M close admission before submitting copied work W shutdown()`() {
        // Given
        val owner = tested.owner()
        val reservation = requireNotNull(owner.reserve())
        whenever(mockDelegate.shutdown()) doAnswer { assertThat(owner.reserve()).isNull() }

        // When
        tested.shutdown()
        assertThrows<RejectedExecutionException> {
            reservation.execute({ mockAction.run() }, { mockCancelled.run() })
        }

        // Then
        verify(mockDelegate, never()).execute(any())
        verify(mockCancelled).run()
        assertThat(tested.completionVersion).isEqualTo(1)
    }

    @Test
    fun `M cancel queued work once W shutdownNow()`() {
        // Given
        val reservation = requireNotNull(tested.owner().reserve())
        reservation.execute({ mockAction.run() }, { mockCancelled.run() })
        val task = argumentCaptor<Runnable>()
        verify(mockDelegate).execute(task.capture())

        // When
        tested.shutdownNow()
        task.firstValue.run()
        tested.shutdownNow()

        // Then
        verify(mockCancelled).run()
        verify(mockAction, never()).run()
        assertThat(tested.completionVersion).isEqualTo(1)
    }

    @Test
    fun `M finish running work once W shutdownNow()`() {
        // Given
        val reservation = requireNotNull(tested.owner().reserve())
        whenever(mockDelegate.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }

        // When
        reservation.execute(
            action = {
                tested.shutdownNow()
                mockAction.run()
            },
            onCancelled = { mockCancelled.run() }
        )

        // Then
        verify(mockAction).run()
        verify(mockCancelled, never()).run()
        assertThat(tested.completionVersion).isEqualTo(1)
    }
}
