/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.integration

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.RejectionAwareCallback
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.core.internal.ContextProvider
import com.datadog.android.core.internal.CoreFeature
import com.datadog.android.core.internal.SdkFeature
import com.datadog.android.core.internal.persistence.AsyncEventWriteScope
import com.datadog.android.core.internal.thread.DiscardableRunnable
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class WriteContextRejectionTest {
    @Mock lateinit var mockCore: CoreFeature

    @Mock lateinit var mockContextProvider: ContextProvider

    @Mock lateinit var mockFeature: Feature

    @Mock lateinit var mockExecutor: ThreadPoolExecutor

    @Mock lateinit var mockLogger: InternalLogger

    @Mock lateinit var mockEventBatchWriter: EventBatchWriter

    @Mock private lateinit var mockWriteCallback: ContextCallback

    @Mock private lateinit var mockRejectionAwareCallback: BatchCallback
    private lateinit var testedFeature: SdkFeature
    private lateinit var testedScope: AsyncEventWriteScope

    @BeforeEach
    fun setup() {
        whenever(mockCore.initialized).thenReturn(AtomicBoolean(true))
        whenever(mockCore.contextExecutorService).thenReturn(mockExecutor)
        whenever(mockFeature.name).thenReturn(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME)
        whenever(mockExecutor.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        testedFeature = SdkFeature(mockCore, mockContextProvider, mockFeature, mockLogger)
        testedScope = AsyncEventWriteScope(mockExecutor, mockEventBatchWriter, Any(), "resources", mockLogger)
    }

    @Test
    fun `M report inactive context W withWriteContext() { callback-aware work }`() {
        // Given
        whenever(mockCore.initialized) doReturn AtomicBoolean(false)

        // When
        testedFeature.withWriteContext(callback = mockWriteCallback)

        // Then
        verify(mockWriteCallback).onRejected()
    }

    @Test
    fun `M report rejected context W withWriteContext() { callback-aware work }`() {
        // Given
        whenever(mockExecutor.execute(any())).thenThrow(RejectedExecutionException())

        // When
        testedFeature.withWriteContext(callback = mockWriteCallback)

        // Then
        verify(mockWriteCallback).onRejected()
    }

    @Test
    fun `M report discarded context W withWriteContext() { callback-aware work }`() {
        // Given
        whenever(mockExecutor.execute(any())) doAnswer {}

        // When
        testedFeature.withWriteContext(callback = mockWriteCallback)
        val work = argumentCaptor<Runnable>()
        verify(mockExecutor).execute(work.capture())
        (work.firstValue as DiscardableRunnable).reject()
        work.firstValue.run()

        // Then
        verify(mockWriteCallback).onRejected()
    }

    @Test
    fun `M report rejected scheduling W invoke() { executor rejects }`() {
        // Given
        whenever(mockExecutor.execute(any())).thenThrow(RejectedExecutionException())

        // When
        testedScope(mockRejectionAwareCallback)

        // Then
        verify(mockRejectionAwareCallback).onRejected()
        verify(mockRejectionAwareCallback, never()).invoke(any())
    }

    @Test
    fun `M report discarded work W reject() + run() { queued callback discarded }`() {
        // Given
        whenever(mockExecutor.execute(any())) doAnswer {}
        testedScope(mockRejectionAwareCallback)
        val task = argumentCaptor<Runnable>()
        verify(mockExecutor).execute(task.capture())

        // When
        (task.firstValue as DiscardableRunnable).reject()
        task.firstValue.run()

        // Then
        verify(mockRejectionAwareCallback).onRejected()
        verify(mockRejectionAwareCallback, never()).invoke(any())
    }

    private interface ContextCallback : (DatadogContext, EventWriteScope) -> Unit, RejectionAwareCallback
    private interface BatchCallback : (EventBatchWriter) -> Unit, RejectionAwareCallback
}
