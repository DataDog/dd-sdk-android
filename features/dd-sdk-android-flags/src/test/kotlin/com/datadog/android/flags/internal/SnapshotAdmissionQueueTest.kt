/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.api.feature.FeatureScopeWithSubmissionResult
import com.datadog.android.flags._FlagsInternalProxy.SnapshotExposureDecision
import com.datadog.android.flags._FlagsInternalProxy.SnapshotExposureDecision.UNAVAILABLE
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

internal class SnapshotAdmissionQueueTest {

    @Test
    fun `M cancel every outstanding deadline on the shared timer W close()`() {
        // Given
        val executor = mock<ScheduledExecutorService>()
        val deadlines = List(2) { mock<ScheduledFuture<*>>() }
        val unused = deadlines.iterator()
        whenever(executor.schedule(any<Runnable>(), eq(5L), eq(TimeUnit.SECONDS))).thenAnswer { unused.next() }
        val createTimer = mock<() -> ScheduledExecutorService> { on { invoke() } doReturn executor }
        val scope = mock<FeatureScopeWithSubmissionResult>()
        val queue = SnapshotAdmissionQueue(createTimer)
        val decisions = mutableListOf<SnapshotExposureDecision>()
        verifyNoInteractions(createTimer)
        repeat(2) { queue.submit(scope, false, decisions::add) { error("scope never ran") } }

        // When
        queue.close()

        // Then
        verify(createTimer).invoke()
        deadlines.forEach { verify(it).cancel(false) }
        verify(executor).shutdown()
        assertThat(decisions).containsExactly(UNAVAILABLE, UNAVAILABLE)
    }

    @Test
    fun `M decline a stopped deadline executor W submit()`() {
        // Given
        val executor = mock<ScheduledExecutorService> { on { isShutdown } doReturn true }
        val queue = SnapshotAdmissionQueue { executor }
        val scope = mock<FeatureScopeWithSubmissionResult>()
        val decisions = mutableListOf<SnapshotExposureDecision>()

        // When
        queue.submit(scope, false, decisions::add) { error("scope never ran") }

        // Then
        assertThat(decisions).containsExactly(UNAVAILABLE)
        verifyNoInteractions(scope)
    }
}
