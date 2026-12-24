/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.api.InternalLogger
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.verifyNoInteractions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

@ExtendWith(MockitoExtension::class)
internal class ExecutorCaptureTaskSchedulerTest {
    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Test
    fun `M unlink completed timers W schedule() + cancel() { worker cannot reach the deadline }`() {
        // Given
        val executor = ScheduledThreadPoolExecutor(1)
        val testedScheduler = ExecutorCaptureTaskScheduler(executor, mockInternalLogger)
        var fakeExecutions = 0
        try {
            // When
            repeat(10000) {
                testedScheduler.schedule(TimeUnit.DAYS.toNanos(1)) { fakeExecutions++ }.cancel()
            }

            // Then
            assertThat(executor.queue).isEmpty()
            assertThat(fakeExecutions).isZero()
            verifyNoInteractions(mockInternalLogger)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `M clear a dequeued action W cancel() { worker is about to execute }`() {
        // Given
        val fakeDequeued = CountDownLatch(1)
        val fakeContinue = CountDownLatch(1)
        val fakeCompleted = CountDownLatch(1)
        val executor = object : ScheduledThreadPoolExecutor(1) {
            override fun beforeExecute(thread: Thread, task: Runnable) {
                fakeDequeued.countDown()
                check(fakeContinue.await(5, TimeUnit.SECONDS))
            }
            override fun afterExecute(task: Runnable, error: Throwable?) {
                fakeCompleted.countDown()
            }
        }
        val testedScheduler = ExecutorCaptureTaskScheduler(executor, mockInternalLogger)
        var fakeExecutions = 0
        try {
            // When
            val work = testedScheduler.schedule(0L) { fakeExecutions++ }
            assertThat(fakeDequeued.await(5, TimeUnit.SECONDS)).isTrue()
            work.cancel()
            fakeContinue.countDown()

            // Then
            assertThat(fakeCompleted.await(5, TimeUnit.SECONDS)).isTrue()
            assertThat(fakeExecutions).isZero()
            assertThat(executor.queue).isEmpty()
            verifyNoInteractions(mockInternalLogger)
        } finally {
            fakeContinue.countDown()
            executor.shutdownNow()
        }
    }
}
