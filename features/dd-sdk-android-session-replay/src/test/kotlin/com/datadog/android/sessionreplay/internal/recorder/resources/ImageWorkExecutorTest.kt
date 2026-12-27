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
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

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
            action = { tested.shutdownNow(); mockAction.run() },
            onCancelled = { mockCancelled.run() }
        )

        // Then
        verify(mockAction).run()
        verify(mockCancelled, never()).run()
        assertThat(tested.completionVersion).isEqualTo(1)
    }
}
