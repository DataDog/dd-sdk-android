/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.utils

import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.thread.BackPressureExecutorService
import com.datadog.android.core.internal.thread.DiscardableRunnable
import com.datadog.android.internal.thread.NamedRunnable
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.datadog.tools.unit.forge.aThrowable
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class ConcurrencyExtTest {
    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Test
    fun `M preserve discard notification W executeSafe() { observable executor }`(
        @Mock mockExecutor: BackPressureExecutorService,
        @Mock mockWork: DiscardableRunnable,
        @StringForgery fakeName: String
    ) {
        // When
        mockExecutor.executeSafe(fakeName, mockInternalLogger, mockWork)

        // Then
        verify(mockExecutor).execute(mockWork)
    }

    @Test
    fun `M reject callback-aware task W executeSafe() { executor rejected submission }`(
        @Mock mockExecutor: BackPressureExecutorService,
        @Mock mockWork: DiscardableRunnable,
        @StringForgery fakeName: String
    ) {
        // Given
        whenever(mockExecutor.execute(any())).thenThrow(RejectedExecutionException())

        // When
        mockExecutor.executeSafe(fakeName, mockInternalLogger, mockWork)

        // Then
        verify(mockWork).reject()
    }

    @Test
    fun `M execute task W executeSafe()`(
        @StringForgery name: String
    ) {
        // Given
        val service: ExecutorService = mock()
        val runnable: Runnable = mock()
        doNothing().whenever(service).execute(runnable)

        // When
        service.executeSafe(name, mockInternalLogger, runnable)

        // Then
        verify(service).execute(runnable)
    }

    @Test
    fun `M wrap task into named unit W executeSafe() { observable executor }`(
        @StringForgery name: String
    ) {
        // Given
        val service: BackPressureExecutorService = mock()
        val runnable: Runnable = mock()
        doNothing().whenever(service).execute(runnable)

        // When
        service.executeSafe(name, mockInternalLogger, runnable)

        // Then
        argumentCaptor<Runnable> {
            verify(service).execute(capture())
            assertThat(allValues).hasSize(1)
            check(firstValue is NamedRunnable)
            firstValue.run()
            verify(runnable).run()
        }
    }

    @Test
    fun `M not wrap task into named unit W executeSafe() { observable executor, already named task }`(
        @StringForgery name: String
    ) {
        // Given
        val service: BackPressureExecutorService = mock()
        val runnable: NamedRunnable = mock()
        doNothing().whenever(service).execute(runnable)

        // When
        service.executeSafe(name, mockInternalLogger, runnable)

        // Then
        verify(service).execute(runnable)
    }

    @Test
    fun `M not throw W executeSafe() {rejected exception}`(
        @StringForgery name: String,
        @StringForgery message: String
    ) {
        // Given
        val service: ExecutorService = mock()
        val runnable: Runnable = mock()
        val exception = RejectedExecutionException(message)
        doThrow(exception).whenever(service).execute(runnable)

        // When
        service.executeSafe(name, mockInternalLogger, runnable)

        // Then
        verify(service).execute(runnable)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            "Unable to schedule $name task on the executor",
            exception
        )
    }

    @Test
    fun `M schedule task W scheduleSafe()`(
        @StringForgery name: String,
        @LongForgery delay: Long,
        @Forgery unit: TimeUnit
    ) {
        // Given
        val service: ScheduledExecutorService = mock()
        val runnable: Runnable = mock()
        val future: ScheduledFuture<*> = mock()
        whenever(service.schedule(runnable, delay, unit)) doReturn future

        // When
        val result: Any? = service.scheduleSafe(name, delay, unit, mockInternalLogger, runnable)

        // Then
        assertThat(result).isSameAs(future)
        verify(service).schedule(runnable, delay, unit)
    }

    @Test
    fun `M not throw W scheduleSafe() {rejected exception}`(
        @StringForgery name: String,
        @LongForgery delay: Long,
        @Forgery unit: TimeUnit,
        @StringForgery message: String
    ) {
        // Given
        val service: ScheduledExecutorService = mock()
        val runnable: Runnable = mock()
        val exception = RejectedExecutionException(message)
        doThrow(exception).whenever(service).schedule(runnable, delay, unit)

        // When
        val result: Any? = service.scheduleSafe(name, delay, unit, mockInternalLogger, runnable)

        // Then
        assertThat(result).isNull()
        verify(service).schedule(runnable, delay, unit)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            "Unable to schedule $name task on the executor",
            exception
        )
    }

    @Test
    fun `M submit task W submitSafe() {runnable}`(
        @StringForgery name: String
    ) {
        // Given
        val service: ExecutorService = mock()
        val runnable: Runnable = mock()
        val future: Future<*> = mock()
        whenever(service.submit(runnable)) doReturn future

        // When
        val result: Any? = service.submitSafe(name, mockInternalLogger, runnable)

        // Then
        assertThat(result).isSameAs(future)
        verify(service).submit(runnable)
    }

    @Test
    fun `M not throw W submitSafe() {runnable, rejected exception}`(
        @StringForgery name: String,
        @StringForgery message: String
    ) {
        // Given
        val service: ExecutorService = mock()
        val runnable: Runnable = mock()
        val exception = RejectedExecutionException(message)
        doThrow(exception).whenever(service).submit(runnable)

        // When
        val result = service.submitSafe(name, mockInternalLogger, runnable)

        // Then
        assertThat(result).isNull()
        verify(service).submit(runnable)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            "Unable to schedule $name task on the executor",
            exception
        )
    }

    @Test
    fun `M submit task W submitSafe() {callable}`(
        @StringForgery name: String
    ) {
        // Given
        val service: ExecutorService = mock()
        val callable: Callable<Any> = mock()
        val future: Future<Any> = mock()
        whenever(service.submit(callable)) doReturn future

        // When
        val result = service.submitSafe(name, mockInternalLogger, callable)

        // Then
        assertThat(result).isSameAs(future)
        verify(service).submit(callable)
    }

    @Test
    fun `M not throw W submitSafe() {callable, rejected exception}`(
        @StringForgery name: String,
        @StringForgery message: String
    ) {
        // Given
        val service: ExecutorService = mock()
        val callable: Callable<Any> = mock()
        val exception = RejectedExecutionException(message)
        doThrow(exception).whenever(service).submit(callable)

        // When
        val result = service.submitSafe(name, mockInternalLogger, callable)

        // Then
        assertThat(result).isNull()
        verify(service).submit(callable)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            "Unable to schedule $name task on the executor",
            exception
        )
    }

    @Test
    fun `M return result W getSafe()`(
        @StringForgery operationName: String
    ) {
        // Given
        val future = mock<Future<Any>>()
        val fakeResult = Any()
        whenever(future.getSafe(operationName, mockInternalLogger)) doReturn fakeResult

        // When
        val result = future.getSafe(operationName, mockInternalLogger)

        // Then
        assertThat(result).isSameAs(fakeResult)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M log error W getSafe() { exception thrown }`(
        @StringForgery operationName: String,
        forge: Forge
    ) {
        // Given
        val future = mock<Future<Any>>()
        val fakeException = forge.anElementFrom(
            ExecutionException(forge.aThrowable()),
            InterruptedException()
        )
        whenever(future.getSafe(operationName, mockInternalLogger)) doThrow fakeException

        // When
        val result = future.getSafe(operationName, mockInternalLogger)

        // Then
        assertThat(result).isNull()
        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.ERROR,
            targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            message = "Unable to get result of the $operationName task",
            throwable = fakeException
        )
    }

    @Test
    fun `M log error to user only W getSafe() { task cancelled }`(
        @StringForgery operationName: String
    ) {
        // Given
        val future = mock<Future<Any>>()
        val fakeException = CancellationException()
        whenever(future.get()) doThrow fakeException

        // When
        val result = future.getSafe(operationName, mockInternalLogger)

        // Then
        assertThat(result).isNull()
        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.ERROR,
            target = InternalLogger.Target.USER,
            message = "Unable to get result of the $operationName task",
            throwable = fakeException
        )
    }

    @Test
    fun `M return result W getSafe() { with timeout }`(
        @StringForgery operationName: String,
        @LongForgery(min = 1L) fakeTimeout: Long
    ) {
        // Given
        val future = mock<Future<Any>>()
        val fakeResult = Any()
        whenever(future.get(fakeTimeout, TimeUnit.SECONDS)) doReturn fakeResult

        // When
        val result = future.getSafe(operationName, fakeTimeout, TimeUnit.SECONDS, mockInternalLogger)

        // Then
        assertThat(result).isSameAs(fakeResult)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M log error W getSafe() { with timeout, exception thrown }`(
        @StringForgery operationName: String,
        @LongForgery(min = 1L) fakeTimeout: Long,
        forge: Forge
    ) {
        // Given
        val future = mock<Future<Any>>()
        val fakeException = forge.anElementFrom(
            ExecutionException(forge.aThrowable()),
            InterruptedException(),
            TimeoutException()
        )
        whenever(future.get(fakeTimeout, TimeUnit.SECONDS)) doThrow fakeException

        // When
        val result = future.getSafe(operationName, fakeTimeout, TimeUnit.SECONDS, mockInternalLogger)

        // Then
        assertThat(result).isNull()
        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.ERROR,
            targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            message = "Unable to get result of the $operationName task",
            throwable = fakeException
        )
    }

    @Test
    fun `M log error to user only W getSafe() { with timeout, task cancelled }`(
        @StringForgery operationName: String,
        @LongForgery(min = 1L) fakeTimeout: Long
    ) {
        // Given
        val future = mock<Future<Any>>()
        val fakeException = CancellationException()
        whenever(future.get(fakeTimeout, TimeUnit.SECONDS)) doThrow fakeException

        // When
        val result = future.getSafe(operationName, fakeTimeout, TimeUnit.SECONDS, mockInternalLogger)

        // Then
        assertThat(result).isNull()
        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.ERROR,
            target = InternalLogger.Target.USER,
            message = "Unable to get result of the $operationName task",
            throwable = fakeException
        )
    }
}
