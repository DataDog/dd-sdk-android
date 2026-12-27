/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class LegacyImageProgressTest {
    @Mock
    lateinit var mockResolver: ResourceResolver

    @Mock
    lateinit var mockReceiver: ResourceResolverCallback

    @Mock
    lateinit var mockRecapture: Runnable

    private lateinit var tested: LegacyImageProgress
    private val fakeScope = Any()
    private var fakeNowNs = 0L

    @BeforeEach
    fun `set up`() {
        tested = LegacyImageProgress(mockResolver)
        whenever(mockResolver.isResourceIdCurrent(any())) doReturn true
    }

    @Test
    fun `M reuse current IDs W callback { automatic retry }`() {
        // Given
        begin()
        tested.callback(1L, mockReceiver)?.onSuccess("resource")
        tested.finish()
        begin()

        // When
        val work = tested.callback(1L, mockReceiver)

        // Then
        assertThat(work).isNull()
        verify(mockReceiver, times(2)).onSuccess("resource")
    }

    @Test
    fun `M invalidate resolved and pending work W begin { external scope changes }`() {
        // Given
        begin()
        tested.callback(1L, mockReceiver)?.onSuccess("resource")
        val late = tested.callback(2L, mockReceiver)
        tested.finish()

        // When
        begin(Any())
        late?.onSuccess("late")
        val first = tested.callback(1L, mockReceiver)
        val second = tested.callback(2L, mockReceiver)

        // Then
        assertThat(first).isNotNull()
        assertThat(second).isNotNull()
        verifyNoInteractions(mockRecapture)
    }

    @Test
    fun `M skip an attempted prefix W callback { capacity returns }`() {
        // Given
        begin()
        tested.callback(1L, mockReceiver)?.onFailure()
        val refused = tested.callback(2L, mockReceiver) as DeferredResourceResolverCallback
        refused.onDeferred()
        tested.finish()
        val ready = argumentCaptor<() -> Unit>()
        verify(mockResolver).whenImageWorkCompletes(any(), ready.capture())
        ready.firstValue()
        ready.firstValue()
        begin()

        // When
        val prefix = tested.callback(1L, mockReceiver)
        val tail = tested.callback(2L, mockReceiver)

        // Then
        assertThat(prefix).isNull()
        assertThat(tail).isNotNull()
        verify(mockRecapture).run()
    }

    @Test
    fun `M discard IDs outside the current snapshot W finish()`() {
        // Given
        begin()
        tested.callback(1L, mockReceiver)?.onSuccess("resource")
        tested.finish()
        begin()
        tested.finish()
        begin()

        // When
        val forgotten = tested.callback(1L, mockReceiver)

        // Then
        assertThat(forgotten).isNotNull()
        verify(mockReceiver).onSuccess("resource")
    }

    @Test
    fun `M reopen the pass W callback { retention membership expired }`() {
        // Given
        begin()
        tested.callback(1L, mockReceiver)?.onSuccess("resource")
        tested.finish()
        whenever(mockResolver.isResourceIdCurrent("resource")) doReturn false
        begin()

        // When
        val work = tested.callback(1L, mockReceiver)

        // Then
        assertThat(work).isNotNull()
        verify(mockReceiver).onSuccess("resource")
    }

    @Test
    fun `M complete and notify once W onSuccess { old snapshot expired }`() {
        // Given
        begin()
        val work = tested.callback(1L, mockReceiver)
        tested.finish()
        fakeNowNs = 101L

        // When
        work?.onSuccess("resource")
        work?.onSuccess("resource")
        work?.onFailure()

        // Then
        verify(mockReceiver).onSuccess("resource")
        verify(mockRecapture).run()
    }

    @Test
    fun `M drop late notifications W stop()`() {
        // Given
        begin()
        val work = tested.callback(1L, mockReceiver)
        tested.finish()
        fakeNowNs = 101L

        // When
        tested.stop()
        work?.onSuccess("resource")

        // Then
        verify(mockResolver).stopImageWork()
        verifyNoInteractions(mockRecapture)
        verify(mockReceiver).onSuccess("resource")
    }

    @Test
    fun `M continue expired work only for a visible active pass W isImageWorkUseful()`() {
        // Given
        begin()
        val work = tested.callback(1L, mockReceiver) as ImageWorkConsumer
        tested.finish()
        fakeNowNs = 101L

        // When
        val reusable = work.isImageWorkUseful()
        tested.stop()
        val cancelled = work.isImageWorkUseful()

        // Then
        assertThat(reusable).isTrue()
        assertThat(cancelled).isFalse()
    }

    @Test
    fun `M stop obsolete work after its original deadline W isImageWorkUseful { new draw }`() {
        // Given
        begin()
        val work = tested.callback(1L, mockReceiver) as ImageWorkConsumer
        tested.finish()
        begin(Any())

        // When
        val onTime = work.isImageWorkUseful()
        fakeNowNs = 101L
        val expired = work.isImageWorkUseful()

        // Then
        assertThat(onTime).isTrue()
        assertThat(expired).isFalse()
    }

    @Test
    fun `M keep stopped requests cancelled W stop and begin { resumed owner }`() {
        // Given
        begin()
        val old = tested.callback(1L, mockReceiver) as ImageWorkConsumer
        tested.finish()
        tested.stop()

        // When
        begin()
        val fresh = tested.callback(1L, mockReceiver) as ImageWorkConsumer

        // Then
        assertThat(old.isImageWorkUseful()).isFalse()
        assertThat(fresh.isImageWorkUseful()).isTrue()
        verify(mockResolver, times(2)).resumeImageWork()
    }

    @Test
    fun `M ignore a replaced request result W onSuccess { same wire ID returns after pruning }`(
        @Mock mockFollowingReceiver: ResourceResolverCallback
    ) {
        // Given
        begin()
        val old = tested.callback(1L, mockReceiver)
        tested.finish()
        begin()
        tested.finish()
        begin()
        val fresh = tested.callback(1L, mockReceiver)
        tested.finish()

        // When
        old?.onSuccess("stale")
        begin()
        val following = tested.callback(1L, mockFollowingReceiver)
        tested.finish()
        fresh?.onSuccess("fresh")

        // Then
        assertThat(following).isNull()
        verify(mockFollowingReceiver).onFailure()
        verify(mockResolver).whenImageWorkCompletes(any(), any())
        verify(mockReceiver).onSuccess("fresh")
    }

    private fun begin(scope: Any = fakeScope) {
        tested.begin(scope, 100L, { fakeNowNs }, { mockRecapture.run() })
    }
}
