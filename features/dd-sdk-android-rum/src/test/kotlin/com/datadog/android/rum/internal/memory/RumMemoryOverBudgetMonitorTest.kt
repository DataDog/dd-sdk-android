/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.memory

import android.app.MemoryBudgetManager
import android.content.Context
import android.os.Looper
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumMonitor
import com.datadog.android.rum.internal.memory.RumMemoryOverBudgetMonitor.Companion.DEFAULT_COOLDOWN_DURATION_NS
import com.datadog.android.rum.internal.memory.RumMemoryOverBudgetMonitor.Companion.MEMORY_BUDGET_MANAGER_UNAVAILABLE_MESSAGE
import com.datadog.android.rum.internal.memory.RumMemoryOverBudgetMonitor.Companion.MEMORY_OVER_BUDGET_ERROR_MESSAGE
import com.datadog.android.rum.internal.memory.RumMemoryOverBudgetMonitor.Companion.READ_BUDGET_ERROR_MESSAGE
import com.datadog.android.rum.internal.memory.RumMemoryOverBudgetMonitor.Companion.READ_USAGE_ERROR_MESSAGE
import com.datadog.android.rum.internal.memory.RumMemoryOverBudgetMonitor.Companion.REGISTER_LISTENER_ERROR_MESSAGE
import com.datadog.android.rum.internal.memory.RumMemoryOverBudgetMonitor.Companion.UNREGISTER_LISTENER_ERROR_MESSAGE
import com.datadog.android.rum.model.ErrorEvent
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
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
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.same
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class RumMemoryOverBudgetMonitorTest {

    private lateinit var testedMonitor: RumMemoryOverBudgetMonitor

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockRumMonitor: RumMonitor

    @Mock
    lateinit var mockContext: Context

    @Mock
    lateinit var mockMemoryBudgetManager: MemoryBudgetManager

    @Mock
    lateinit var mockLooper: Looper

    @Mock
    lateinit var mockExecutorService: ExecutorService

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockContext.getSystemService(MemoryBudgetManager::class.java)) doReturn mockMemoryBudgetManager
        whenever(mockExecutorService.execute(any())) doAnswer {
            it.getArgument<Runnable>(0).run()
        }
        GlobalRumMonitor.registerIfAbsent(mockRumMonitor, mockSdkCore)

        testedMonitor = RumMemoryOverBudgetMonitor(
            sdkCore = mockSdkCore,
            callbackLooper = mockLooper,
            executorService = mockExecutorService
        )
    }

    @AfterEach
    fun `tear down`() {
        GlobalRumMonitor.clear()
    }

    @Test
    fun `M register process over-budget listener W register()`() {
        // When
        testedMonitor.register(mockContext)

        // Then
        verify(mockMemoryBudgetManager).registerProcessOverBudgetListener(same(mockLooper), any())
    }

    @Test
    fun `M ignore duplicate registration W register() twice`() {
        // When
        testedMonitor.register(mockContext)
        testedMonitor.register(mockContext)

        // Then
        verify(mockMemoryBudgetManager).registerProcessOverBudgetListener(same(mockLooper), any())
    }

    @Test
    fun `M unregister listener once W register() + unregister() twice`() {
        // Given
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        testedMonitor.unregister()
        testedMonitor.unregister()

        // Then
        verify(mockMemoryBudgetManager).unregisterProcessOverBudgetListener(same(listener))
    }

    @Test
    fun `M do nothing W unregister() {not registered}`() {
        // When
        testedMonitor.unregister()

        // Then
        verifyNoInteractions(mockMemoryBudgetManager)
    }

    @Test
    fun `M log warning and not throw W register() {MemoryBudgetManager unavailable}`() {
        // Given
        whenever(mockContext.getSystemService(MemoryBudgetManager::class.java)) doReturn null

        // When
        assertDoesNotThrow { testedMonitor.register(mockContext) }

        // Then
        verifyNoInteractions(mockMemoryBudgetManager)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            MEMORY_BUDGET_MANAGER_UNAVAILABLE_MESSAGE,
            throwable = null,
            onlyOnce = true
        )
    }

    @Test
    fun `M log warning and not throw W register() {getSystemService throws}`(
        forge: Forge
    ) {
        // Given
        val fakeThrowable: Throwable = forge.anElementFrom(
            NoClassDefFoundError(forge.aString()),
            SecurityException(forge.aString()),
            IllegalStateException(forge.aString())
        )
        whenever(mockContext.getSystemService(MemoryBudgetManager::class.java)) doThrow fakeThrowable

        // When
        assertDoesNotThrow { testedMonitor.register(mockContext) }

        // Then
        verifyNoInteractions(mockMemoryBudgetManager)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            MEMORY_BUDGET_MANAGER_UNAVAILABLE_MESSAGE,
            throwable = fakeThrowable,
            onlyOnce = true
        )
    }

    @Test
    fun `M log warning and allow retry W register() {registerProcessOverBudgetListener throws}`(
        forge: Forge
    ) {
        // Given
        val fakeException: RuntimeException = forge.anElementFrom(
            IllegalStateException(forge.aString()),
            SecurityException(forge.aString())
        )
        whenever(mockMemoryBudgetManager.registerProcessOverBudgetListener(any(), any())) doThrow fakeException

        // When
        assertDoesNotThrow { testedMonitor.register(mockContext) }
        doNothing().whenever(mockMemoryBudgetManager).registerProcessOverBudgetListener(any(), any())
        testedMonitor.register(mockContext)

        // Then
        verify(mockMemoryBudgetManager, times(2)).registerProcessOverBudgetListener(same(mockLooper), any())
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            REGISTER_LISTENER_ERROR_MESSAGE,
            throwable = fakeException,
            onlyOnce = true
        )
    }

    @Test
    fun `M log warning and clear registration W unregister() {unregister throws}`(
        forge: Forge
    ) {
        // Given
        val fakeException: RuntimeException = forge.anElementFrom(
            IllegalStateException(forge.aString()),
            SecurityException(forge.aString())
        )
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()
        whenever(mockMemoryBudgetManager.unregisterProcessOverBudgetListener(any())) doThrow fakeException

        // When
        assertDoesNotThrow { testedMonitor.unregister() }
        testedMonitor.unregister()

        // Then
        verify(mockMemoryBudgetManager).unregisterProcessOverBudgetListener(same(listener))
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            UNREGISTER_LISTENER_ERROR_MESSAGE,
            throwable = fakeException,
            onlyOnce = true
        )
    }

    @Test
    fun `M offload work and use callback budget bytes without IPC W onOverBudget() {valid callback budget}`(
        @LongForgery(min = 1L) fakeCallbackBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long
    ) {
        // Given
        val deferredExecutor: ExecutorService = mock()
        testedMonitor = RumMemoryOverBudgetMonitor(
            sdkCore = mockSdkCore,
            callbackLooper = mockLooper,
            executorService = deferredExecutor
        )
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doReturn fakeUsageBytes
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        listener.onOverBudget(fakeCallbackBudgetBytes)

        // Then - no Binder IPC or RUM emission on callback looper
        verifyNoInteractions(mockRumMonitor)
        verify(mockMemoryBudgetManager, never()).processCurrentUsageBytes
        verify(mockMemoryBudgetManager, never()).processBudgetBytes

        // When - offloaded task runs on executor
        val runnableCaptor = argumentCaptor<Runnable>()
        verify(deferredExecutor).execute(runnableCaptor.capture())
        runnableCaptor.firstValue.run()

        // Then - uses callbackBudgetBytes directly without calling processBudgetBytes
        verify(mockMemoryBudgetManager).processCurrentUsageBytes
        verify(mockMemoryBudgetManager, never()).processBudgetBytes
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).addError(
                eq(
                    "$MEMORY_OVER_BUDGET_ERROR_MESSAGE " +
                        "(usage: $fakeUsageBytes bytes, budget: $fakeCallbackBudgetBytes bytes)"
                ),
                eq(RumErrorSource.SOURCE),
                isNull(),
                capture()
            )
            assertThat(firstValue).containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    RumAttributes.INTERNAL_ERROR_CATEGORY to ErrorEvent.Category.MEMORY_WARNING,
                    RumAttributes.INTERNAL_ERROR_MEMORY_BUDGET_BYTES to fakeCallbackBudgetBytes,
                    RumAttributes.INTERNAL_ERROR_MEMORY_USAGE_BYTES to fakeUsageBytes
                )
            )
        }
    }

    @Test
    fun `M handle rejected execution safely W onOverBudget() {executor rejects task}`(
        @LongForgery(min = 1L) fakeCallbackBudgetBytes: Long,
        forge: Forge
    ) {
        // Given
        val fakeException = RejectedExecutionException(forge.aString())
        whenever(mockExecutorService.execute(any())) doThrow fakeException
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        assertDoesNotThrow { listener.onOverBudget(fakeCallbackBudgetBytes) }

        // Then
        verifyNoInteractions(mockRumMonitor)
        verify(mockMemoryBudgetManager, never()).processCurrentUsageBytes
        verify(mockMemoryBudgetManager, never()).processBudgetBytes
    }

    @Test
    fun `M fallback to manager processBudgetBytes W onOverBudget() {callback budget invalid}`(
        @LongForgery(min = 1L) fakeManagerBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long,
        forge: Forge
    ) {
        // Given
        val invalidCallbackBudgetBytes = forge.anElementFrom(
            MemoryBudgetManager.LIMIT_IS_DISABLED,
            forge.aLong(min = Long.MIN_VALUE, max = -1L)
        )
        whenever(mockMemoryBudgetManager.processBudgetBytes) doReturn fakeManagerBudgetBytes
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doReturn fakeUsageBytes
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        listener.onOverBudget(invalidCallbackBudgetBytes)

        // Then
        verify(mockMemoryBudgetManager).processBudgetBytes
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).addError(
                eq(
                    "$MEMORY_OVER_BUDGET_ERROR_MESSAGE " +
                        "(usage: $fakeUsageBytes bytes, budget: $fakeManagerBudgetBytes bytes)"
                ),
                eq(RumErrorSource.SOURCE),
                isNull(),
                capture()
            )
            assertThat(firstValue).containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    RumAttributes.INTERNAL_ERROR_CATEGORY to ErrorEvent.Category.MEMORY_WARNING,
                    RumAttributes.INTERNAL_ERROR_MEMORY_BUDGET_BYTES to fakeManagerBudgetBytes,
                    RumAttributes.INTERNAL_ERROR_MEMORY_USAGE_BYTES to fakeUsageBytes
                )
            )
        }
    }

    @Test
    fun `M omit budget bytes attribute and log warning W onOverBudget() {callback budget invalid and manager throws}`(
        @LongForgery(min = 1L) fakeUsageBytes: Long,
        forge: Forge
    ) {
        // Given
        val fakeException: RuntimeException = forge.anElementFrom(
            UnsupportedOperationException(forge.aString()),
            SecurityException(forge.aString())
        )
        whenever(mockMemoryBudgetManager.processBudgetBytes) doThrow fakeException
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doReturn fakeUsageBytes
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        listener.onOverBudget(MemoryBudgetManager.LIMIT_IS_DISABLED)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            READ_BUDGET_ERROR_MESSAGE,
            throwable = fakeException,
            onlyOnce = true
        )
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).addError(
                eq("$MEMORY_OVER_BUDGET_ERROR_MESSAGE (usage: $fakeUsageBytes bytes)"),
                eq(RumErrorSource.SOURCE),
                isNull(),
                capture()
            )
            assertThat(firstValue).containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    RumAttributes.INTERNAL_ERROR_CATEGORY to ErrorEvent.Category.MEMORY_WARNING,
                    RumAttributes.INTERNAL_ERROR_MEMORY_USAGE_BYTES to fakeUsageBytes
                )
            )
        }
    }

    @Test
    fun `M omit budget bytes attribute W onOverBudget() {budget bytes disabled}`(
        @LongForgery(min = 1L) fakeUsageBytes: Long
    ) {
        // Given
        whenever(mockMemoryBudgetManager.processBudgetBytes) doReturn MemoryBudgetManager.LIMIT_IS_DISABLED
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doReturn fakeUsageBytes
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        listener.onOverBudget(MemoryBudgetManager.LIMIT_IS_DISABLED)

        // Then
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).addError(
                eq("$MEMORY_OVER_BUDGET_ERROR_MESSAGE (usage: $fakeUsageBytes bytes)"),
                eq(RumErrorSource.SOURCE),
                isNull(),
                capture()
            )
            assertThat(firstValue).containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    RumAttributes.INTERNAL_ERROR_CATEGORY to ErrorEvent.Category.MEMORY_WARNING,
                    RumAttributes.INTERNAL_ERROR_MEMORY_USAGE_BYTES to fakeUsageBytes
                )
            )
        }
    }

    @Test
    fun `M omit usage bytes attribute and log warning W onOverBudget() {processCurrentUsageBytes throws}`(
        @LongForgery(min = 1L) fakeCallbackBudgetBytes: Long,
        forge: Forge
    ) {
        // Given
        val fakeException: RuntimeException = forge.anElementFrom(
            UnsupportedOperationException(forge.aString()),
            SecurityException(forge.aString()),
            NumberFormatException(forge.aString())
        )
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doThrow fakeException
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        listener.onOverBudget(fakeCallbackBudgetBytes)

        // Then
        verify(mockMemoryBudgetManager, never()).processBudgetBytes
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            READ_USAGE_ERROR_MESSAGE,
            throwable = fakeException,
            onlyOnce = true
        )
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).addError(
                eq("$MEMORY_OVER_BUDGET_ERROR_MESSAGE (budget: $fakeCallbackBudgetBytes bytes)"),
                eq(RumErrorSource.SOURCE),
                isNull(),
                capture()
            )
            assertThat(firstValue).containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    RumAttributes.INTERNAL_ERROR_CATEGORY to ErrorEvent.Category.MEMORY_WARNING,
                    RumAttributes.INTERNAL_ERROR_MEMORY_BUDGET_BYTES to fakeCallbackBudgetBytes
                )
            )
        }
    }

    @Test
    fun `M emit base error message and omit memory attributes W onOverBudget() {usage throws and budget disabled}`(
        forge: Forge
    ) {
        // Given
        val fakeException = UnsupportedOperationException(forge.aString())
        whenever(mockMemoryBudgetManager.processBudgetBytes) doReturn MemoryBudgetManager.LIMIT_IS_DISABLED
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doThrow fakeException
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        listener.onOverBudget(MemoryBudgetManager.LIMIT_IS_DISABLED)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            READ_USAGE_ERROR_MESSAGE,
            throwable = fakeException,
            onlyOnce = true
        )
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).addError(
                eq(MEMORY_OVER_BUDGET_ERROR_MESSAGE),
                eq(RumErrorSource.SOURCE),
                isNull(),
                capture()
            )
            assertThat(firstValue).containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    RumAttributes.INTERNAL_ERROR_CATEGORY to ErrorEvent.Category.MEMORY_WARNING
                )
            )
        }
    }

    @Test
    fun `M skip reporting error W unregister() before offloaded onOverBudget() runs`(
        @LongForgery(min = 1L) fakeCallbackBudgetBytes: Long
    ) {
        // Given
        val deferredExecutor: ExecutorService = mock()
        testedMonitor = RumMemoryOverBudgetMonitor(
            sdkCore = mockSdkCore,
            callbackLooper = mockLooper,
            executorService = deferredExecutor
        )
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()
        listener.onOverBudget(fakeCallbackBudgetBytes)

        val runnableCaptor = argumentCaptor<Runnable>()
        verify(deferredExecutor).execute(runnableCaptor.capture())

        // When
        testedMonitor.unregister()
        runnableCaptor.firstValue.run()

        // Then
        verifyNoInteractions(mockRumMonitor)
        verify(mockMemoryBudgetManager, never()).processBudgetBytes
        verify(mockMemoryBudgetManager, never()).processCurrentUsageBytes
    }

    @Test
    fun `M isolate over-budget events per sdkCore W register() {two sdkCore instances}`(
        @LongForgery(min = 1L) fakeBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long
    ) {
        // Given
        val mockSecondSdkCore: FeatureSdkCore = mock {
            on { internalLogger } doReturn mock()
            on { timeProvider } doReturn mock()
        }
        val mockSecondRumMonitor: RumMonitor = mock()
        GlobalRumMonitor.registerIfAbsent(mockSecondRumMonitor, mockSecondSdkCore)
        val secondMonitor = RumMemoryOverBudgetMonitor(
            sdkCore = mockSecondSdkCore,
            callbackLooper = mockLooper,
            executorService = mockExecutorService
        )
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doReturn fakeUsageBytes

        // When
        testedMonitor.register(mockContext)
        secondMonitor.register(mockContext)
        val listenerCaptor = argumentCaptor<MemoryBudgetManager.OnOverBudgetListener>()
        verify(mockMemoryBudgetManager, times(2))
            .registerProcessOverBudgetListener(same(mockLooper), listenerCaptor.capture())

        val firstListener = listenerCaptor.firstValue
        val secondListener = listenerCaptor.secondValue
        firstListener.onOverBudget(fakeBudgetBytes)

        // Then
        val expectedMessage = "$MEMORY_OVER_BUDGET_ERROR_MESSAGE " +
            "(usage: $fakeUsageBytes bytes, budget: $fakeBudgetBytes bytes)"
        verify(mockRumMonitor).addError(
            eq(expectedMessage),
            eq(RumErrorSource.SOURCE),
            isNull(),
            any()
        )
        verifyNoInteractions(mockSecondRumMonitor)

        // When
        testedMonitor.unregister()
        secondListener.onOverBudget(fakeBudgetBytes)

        // Then
        verify(mockMemoryBudgetManager).unregisterProcessOverBudgetListener(same(firstListener))
        verify(mockMemoryBudgetManager, never()).unregisterProcessOverBudgetListener(same(secondListener))
        verify(mockSecondRumMonitor).addError(
            eq(expectedMessage),
            eq(RumErrorSource.SOURCE),
            isNull(),
            any()
        )
    }

    @Test
    fun `M emit immediately W onOverBudget() {first event with zero or negative elapsed time}`(
        @LongForgery(min = 1L) fakeCallbackBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long,
        forge: Forge
    ) {
        // Given
        val fakeInitialElapsedTimeNs = forge.anElementFrom(
            0L,
            forge.aLong(min = -1_000_000_000_000L, max = -1L)
        )
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()) doReturn fakeInitialElapsedTimeNs
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doReturn fakeUsageBytes
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        listener.onOverBudget(fakeCallbackBudgetBytes)

        // Then
        verify(mockMemoryBudgetManager).processCurrentUsageBytes
        verify(mockRumMonitor).addError(
            eq(
                "$MEMORY_OVER_BUDGET_ERROR_MESSAGE " +
                    "(usage: $fakeUsageBytes bytes, budget: $fakeCallbackBudgetBytes bytes)"
            ),
            eq(RumErrorSource.SOURCE),
            isNull(),
            any()
        )
    }

    @Test
    fun `M suppress repeated callbacks within cooldown window W onOverBudget()`(
        @LongForgery(min = 1L) fakeCallbackBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long,
        forge: Forge
    ) {
        // Given
        val fakeStartElapsedTimeNs = forge.aLong(min = -1_000_000_000_000L, max = 1_000_000_000_000L)
        val fakeWithinCooldownDeltaNs = forge.aLong(min = 0L, max = DEFAULT_COOLDOWN_DURATION_NS)
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()).thenReturn(
            fakeStartElapsedTimeNs,
            fakeStartElapsedTimeNs + fakeWithinCooldownDeltaNs
        )
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doReturn fakeUsageBytes
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        listener.onOverBudget(fakeCallbackBudgetBytes)
        listener.onOverBudget(fakeCallbackBudgetBytes)

        // Then
        verify(mockMemoryBudgetManager, times(1)).processCurrentUsageBytes
        verify(mockMemoryBudgetManager, never()).processBudgetBytes
        verify(mockRumMonitor, times(1)).addError(any(), any(), isNull(), any())
    }

    @Test
    fun `M emit again and reset cooldown window W onOverBudget() {after cooldown elapsed}`(
        @LongForgery(min = 1L) fakeCallbackBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long,
        forge: Forge
    ) {
        // Given
        val fakeStartElapsedTimeNs = forge.aLong(min = -1_000_000_000_000L, max = 1_000_000_000_000L)
        val secondEventTimeNs = fakeStartElapsedTimeNs + DEFAULT_COOLDOWN_DURATION_NS +
            forge.aLong(min = 0L, max = DEFAULT_COOLDOWN_DURATION_NS)
        val thirdEventWithinNewCooldownNs = secondEventTimeNs +
            forge.aLong(min = 0L, max = DEFAULT_COOLDOWN_DURATION_NS)
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()).thenReturn(
            fakeStartElapsedTimeNs,
            secondEventTimeNs,
            thirdEventWithinNewCooldownNs
        )
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doReturn fakeUsageBytes
        testedMonitor.register(mockContext)
        val listener = captureRegisteredListener()

        // When
        listener.onOverBudget(fakeCallbackBudgetBytes)
        listener.onOverBudget(fakeCallbackBudgetBytes)
        listener.onOverBudget(fakeCallbackBudgetBytes)

        // Then
        verify(mockMemoryBudgetManager, times(2)).processCurrentUsageBytes
        verify(mockRumMonitor, times(2)).addError(any(), any(), isNull(), any())
    }

    @Test
    fun `M reset cooldown state W unregister() + register()`(
        @LongForgery(min = 1L) fakeCallbackBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long,
        forge: Forge
    ) {
        // Given
        val fakeStartElapsedTimeNs = forge.aLong(min = -1_000_000_000_000L, max = 1_000_000_000_000L)
        val fakeWithinCooldownTimeNs = fakeStartElapsedTimeNs +
            forge.aLong(min = 0L, max = DEFAULT_COOLDOWN_DURATION_NS)
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()).thenReturn(
            fakeStartElapsedTimeNs,
            fakeWithinCooldownTimeNs
        )
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doReturn fakeUsageBytes
        testedMonitor.register(mockContext)
        val firstListener = captureRegisteredListener()
        firstListener.onOverBudget(fakeCallbackBudgetBytes)

        // When
        testedMonitor.unregister()
        testedMonitor.register(mockContext)
        val listenerCaptor = argumentCaptor<MemoryBudgetManager.OnOverBudgetListener>()
        verify(mockMemoryBudgetManager, times(2))
            .registerProcessOverBudgetListener(same(mockLooper), listenerCaptor.capture())
        listenerCaptor.secondValue.onOverBudget(fakeCallbackBudgetBytes)

        // Then
        verify(mockMemoryBudgetManager, times(2)).processCurrentUsageBytes
        verify(mockRumMonitor, times(2)).addError(any(), any(), isNull(), any())
    }

    @Test
    fun `M not consume cooldown slot W stale callback runs after re-register()`(
        @LongForgery(min = 1L) fakeCallbackBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long,
        forge: Forge
    ) {
        // Given
        val deferredExecutor: ExecutorService = mock()
        testedMonitor = RumMemoryOverBudgetMonitor(
            sdkCore = mockSdkCore,
            callbackLooper = mockLooper,
            executorService = deferredExecutor
        )
        val fakeElapsedTimeNs = forge.aLong(min = -1_000_000_000_000L, max = 1_000_000_000_000L)
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()) doReturn fakeElapsedTimeNs
        whenever(mockMemoryBudgetManager.processCurrentUsageBytes) doReturn fakeUsageBytes

        testedMonitor.register(mockContext)
        val firstListener = captureRegisteredListener()
        firstListener.onOverBudget(fakeCallbackBudgetBytes)
        val firstRunnableCaptor = argumentCaptor<Runnable>()
        verify(deferredExecutor).execute(firstRunnableCaptor.capture())

        testedMonitor.unregister()
        testedMonitor.register(mockContext)
        val listenerCaptor = argumentCaptor<MemoryBudgetManager.OnOverBudgetListener>()
        verify(mockMemoryBudgetManager, times(2))
            .registerProcessOverBudgetListener(same(mockLooper), listenerCaptor.capture())

        // When - stale callback from unregistered listener runs first, then active listener fires
        firstRunnableCaptor.firstValue.run()
        listenerCaptor.secondValue.onOverBudget(fakeCallbackBudgetBytes)
        val allRunnablesCaptor = argumentCaptor<Runnable>()
        verify(deferredExecutor, times(2)).execute(allRunnablesCaptor.capture())
        allRunnablesCaptor.secondValue.run()

        // Then
        verify(mockMemoryBudgetManager, times(1)).processCurrentUsageBytes
        verify(mockRumMonitor, times(1)).addError(any(), any(), isNull(), any())
    }

    private fun captureRegisteredListener(): MemoryBudgetManager.OnOverBudgetListener {
        return argumentCaptor<MemoryBudgetManager.OnOverBudgetListener> {
            verify(mockMemoryBudgetManager).registerProcessOverBudgetListener(same(mockLooper), capture())
        }.firstValue
    }
}
