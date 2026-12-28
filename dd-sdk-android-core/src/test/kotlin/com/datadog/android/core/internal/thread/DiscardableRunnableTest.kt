/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.thread

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.RejectionAwareCallback
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Extensions(ExtendWith(MockitoExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
internal class DiscardableRunnableTest {
    @Mock lateinit var mockAction: () -> Unit

    @Mock lateinit var mockRejected: () -> Unit

    @Test
    fun `M contain recoverable callback errors W notifyRejected`(
        @Mock mockCallback: RejectionAwareCallback,
        @Mock mockLogger: InternalLogger
    ) {
        // Given
        whenever(mockCallback.onRejected()) doThrow AssertionError("Client callback failed")

        // When / Then
        assertDoesNotThrow { mockCallback.notifyRejected(mockLogger) }
    }

    @Test
    fun `M propagate fatal callback errors W notifyRejected`(
        @Mock mockCallback: RejectionAwareCallback,
        @Mock mockLogger: InternalLogger
    ) {
        // Given
        whenever(mockCallback.onRejected()) doThrow OutOfMemoryError("Fatal callback failure")

        // When / Then
        assertThrows<OutOfMemoryError> { mockCallback.notifyRejected(mockLogger) }
    }

    @Test
    fun `M run once W run() + reject() + run()`() {
        // Given
        val tested = DiscardableRunnable("write", mockAction, mockRejected)

        // When
        tested.run()
        tested.reject()
        tested.run()

        // Then
        verify(mockAction).invoke()
        verify(mockRejected, never()).invoke()
    }

    @Test
    fun `M reject once W reject() + run() + reject()`() {
        // Given
        val tested = DiscardableRunnable("write", mockAction, mockRejected)

        // When
        tested.reject()
        tested.run()
        tested.reject()

        // Then
        verify(mockRejected).invoke()
        verify(mockAction, never()).invoke()
    }

    @Test
    fun `M leave running work alone W reject() { action already claimed }`() {
        // Given
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        val tested = DiscardableRunnable("write", {
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            mockAction()
        }, mockRejected)

        // When
        val work = executor.submit(tested)
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue()
            tested.reject()
        } finally {
            release.countDown()
            executor.shutdown()
        }

        // Then
        work.get(10, TimeUnit.SECONDS)
        verify(mockAction).invoke()
        verify(mockRejected, never()).invoke()
    }
}
