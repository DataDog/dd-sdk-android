/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature.Companion.FLAGS_FEATURE_NAME
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.selection.CanonicalFlagSelection
import com.datadog.android.flags.internal.selection.FlagSelectionError
import com.datadog.android.flags.internal.signing.ResponseSigningContext
import com.datadog.android.flags.internal.signing.ResponseSigningFactory
import com.datadog.android.flags.internal.storage.ExposureEventRecordWriter
import com.datadog.android.flags.internal.storage.NoOpRecordWriter
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.internal.lifecycle.ProcessLifecycleMonitor
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.Mockito.mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@ExtendWith(MockitoExtension::class, ForgeExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class FlagsFeatureTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockExecutorService: ExecutorService

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockContext: Context

    @Mock
    lateinit var mockProcessLifecycleMonitor: ProcessLifecycleMonitor

    @Mock
    lateinit var mockProcessLifecycleMonitorProvider: (Application) -> ProcessLifecycleMonitor

    @Mock
    lateinit var mockResponseSigningFactory: ResponseSigningFactory

    @Mock
    lateinit var mockResponseSigningContext: ResponseSigningContext

    private lateinit var testedFeature: FlagsFeature

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.timeProvider) doReturn mock()
        whenever(mockSdkCore.createSingleThreadExecutorService(any())) doReturn mockExecutorService
        whenever(mockProcessLifecycleMonitorProvider.invoke(any())) doReturn mockProcessLifecycleMonitor
        whenever(mockResponseSigningFactory.context()) doReturn mockResponseSigningContext

        // Setup mockContext with default release build (flags = 0)
        val applicationInfo = ApplicationInfo()
        whenever(mockContext.applicationInfo) doReturn applicationInfo

        testedFeature = FlagsFeature(
            sdkCore = mockSdkCore,
            flagsConfiguration = FlagsConfiguration.Builder().build(),
            processLifecycleMonitorProvider = mockProcessLifecycleMonitorProvider
        )
    }

    @ParameterizedTest
    @EnumSource(ExperimentationOptOutMode::class, names = ["IMMEDIATE", "FUTURE_EXPERIMENTS_ONLY"])
    fun `M warn outside registration lock W getOrRegisterNewClient() {concurrent mode mismatch}`(
        requestedMode: ExperimentationOptOutMode
    ) {
        // Given
        val fakeClientName = "concurrent-registration"
        val mockWinner = mock<DatadogFlagsClient>()
        whenever(mockWinner.experimentationOptOut) doReturn ExperimentationOptOut(ExperimentationOptOutMode.DISABLED)
        val factoryEntered = CountDownLatch(1)
        val releaseFactory = CountDownLatch(1)
        val contenderStarted = CountDownLatch(1)
        val warningEntered = CountDownLatch(1)
        val releaseWarning = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(3)
        doAnswer {
            warningEntered.countDown()
            check(releaseWarning.await(5, TimeUnit.SECONDS))
            null
        }.whenever(
            mockInternalLogger
        ).log(any(), eq(InternalLogger.Target.USER), any(), anyOrNull(), any(), anyOrNull())

        try {
            val winner = executor.submit<FlagsClient> {
                testedFeature.getOrRegisterNewClient(fakeClientName, ExperimentationOptOutMode.DISABLED) {
                    factoryEntered.countDown()
                    check(releaseFactory.await(5, TimeUnit.SECONDS))
                    mockWinner
                }
            }
            check(factoryEntered.await(5, TimeUnit.SECONDS))

            // When
            val contender = executor.submit<FlagsClient> {
                contenderStarted.countDown()
                testedFeature.getOrRegisterNewClient(fakeClientName, requestedMode) {
                    error("The losing registration must not create a client")
                }
            }
            check(contenderStarted.await(5, TimeUnit.SECONDS))
            releaseFactory.countDown()

            // Then
            assertThat(warningEntered.await(2, TimeUnit.SECONDS)).isTrue()
            assertThat(
                executor.submit<FlagsClient?> { testedFeature.getClient(fakeClientName) }
                    .get(2, TimeUnit.SECONDS)
            ).isSameAs(mockWinner)
            releaseWarning.countDown()
            assertThat(winner.get(2, TimeUnit.SECONDS)).isSameAs(mockWinner)
            assertThat(contender.get(2, TimeUnit.SECONDS)).isSameAs(mockWinner)
            mockInternalLogger.verifyLog(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                "[Datadog Flags] Attempted to create a FlagsClient named '$fakeClientName' " +
                    "with experimentation opt-out mode $requestedMode, but one already exists with mode DISABLED. " +
                    "The existing client will be used. Use a separate client name for each mode."
            )
        } finally {
            releaseFactory.countDown()
            releaseWarning.countDown()
            executor.shutdownNow()
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue()
        }
    }

    // region Lifecycle Methods

    @Test
    fun `M initialize processor and dataWriter W onInitialize`() {
        // Given
        assertThat(testedFeature.processor).isInstanceOf(NoOpEventsProcessor::class.java)
        assertThat(testedFeature.dataWriter).isInstanceOf(NoOpRecordWriter::class.java)

        // When
        testedFeature.onInitialize(mockContext)

        // Then
        assertThat(testedFeature.processor).isInstanceOf(ExposureEventsProcessor::class.java)
        assertThat(testedFeature.dataWriter).isInstanceOf(ExposureEventRecordWriter::class.java)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M report a repeat W processEvent() twice {consent denied}`(
        trackExposures: Boolean,
        forge: Forge
    ) {
        // Given
        testedFeature = FlagsFeature(mockSdkCore, FlagsConfiguration.Builder().trackExposures(trackExposures).build())
        val flag = PrecomputedFlag(
            "boolean",
            "true",
            true,
            forge.anAlphabeticalString(),
            forge.anAlphabeticalString(),
            JSONObject(),
            "TARGETING_MATCH"
        )
        val context = EvaluationContext(forge.anAlphabeticalString())
        val flagKey = forge.anAlphabeticalString()
        testedFeature.onInitialize(mockContext)
        testedFeature.processor.updateTrackingConsent(null, TrackingConsent.NOT_GRANTED)

        // When
        val first = testedFeature.processor.processEvent(flagKey, context, flag)
        val second = testedFeature.processor.processEvent(flagKey, context, flag)

        // Then
        assertThat(first).isFalse()
        assertThat(second).isTrue()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M preserve startup deduplication W processEvent() + updateTrackingConsent() + processEvent()`(
        trackExposures: Boolean,
        forge: Forge
    ) {
        // Given
        testedFeature = FlagsFeature(mockSdkCore, FlagsConfiguration.Builder().trackExposures(trackExposures).build())
        val flag = PrecomputedFlag(
            "boolean",
            "true",
            true,
            forge.anAlphabeticalString(),
            forge.anAlphabeticalString(),
            JSONObject(),
            "TARGETING_MATCH"
        )
        val context = EvaluationContext(forge.anAlphabeticalString())
        val flagKey = forge.anAlphabeticalString()
        testedFeature.onInitialize(mockContext)

        // When
        val first = testedFeature.processor.processEvent(flagKey, context, flag)
        val second = testedFeature.processor.processEvent(flagKey, context, flag)
        testedFeature.processor.updateTrackingConsent(null, TrackingConsent.GRANTED)
        val afterGrant = testedFeature.processor.processEvent(flagKey, context, flag)

        // Then
        assertThat(first).isFalse()
        assertThat(second).isTrue()
        assertThat(afterGrant).isTrue()
        if (trackExposures) {
            verify(mockSdkCore).getFeature(FLAGS_FEATURE_NAME)
        } else {
            verify(mockSdkCore, never()).getFeature(FLAGS_FEATURE_NAME)
        }
    }

    @Test
    fun `M initialize precomputedRequestFactory W constructor`() {
        // When

        // Then
        assertThat(
            testedFeature.precomputedRequestFactory
        ).isNotNull()
    }

    @Test
    fun `M expose the canonical flag selection W constructor { valid selection }`() {
        // When
        val feature = FlagsFeature(
            sdkCore = mockSdkCore,
            flagsConfiguration = FlagsConfiguration.Builder()
                .flagSelection(tags = listOf(" web", "mobile", "web"), keyPatterns = listOf("checkout-*"))
                .build()
        )

        // Then
        assertThat(feature.flagSelection)
            .isEqualTo(CanonicalFlagSelection(tags = listOf("mobile", "web"), keyPatterns = listOf("checkout-*")))
        assertThat(feature.precomputedRequestFactory.sendsFlagSelection).isTrue()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("selectionsWithoutValues")
    fun `M send no selection and log nothing W onInitialize() { no values after canonicalization }`(
        description: String,
        tags: List<String>?,
        keyPatterns: List<String>?
    ) {
        // Given
        val feature = FlagsFeature(
            sdkCore = mockSdkCore,
            flagsConfiguration = FlagsConfiguration.Builder()
                .flagSelection(tags = tags, keyPatterns = keyPatterns)
                .build()
        )

        // When
        feature.onInitialize(mockContext)

        // Then
        assertThat(feature.flagSelection).describedAs(description).isNull()
        assertThat(feature.precomputedRequestFactory.sendsFlagSelection).describedAs(description).isFalse()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            { "flagSelection" in it },
            mode = never()
        )
        FlagSelectionError.entries.forEach {
            mockInternalLogger.verifyLog(
                InternalLogger.Level.DEBUG,
                InternalLogger.Target.TELEMETRY,
                "Flag selection dropped",
                mode = never(),
                additionalProperties = mapOf("reason" to it.reason)
            )
        }
    }

    @Test
    fun `M log the dropped flag selection W onInitialize() { selection over a limit }`() {
        // Given
        val feature = FlagsFeature(
            sdkCore = mockSdkCore,
            flagsConfiguration = FlagsConfiguration.Builder()
                .flagSelection(tags = List(32) { "tag-$it" }, keyPatterns = emptyList())
                .build()
        )

        // When
        feature.onInitialize(mockContext)

        // Then
        assertThat(feature.flagSelection).isNull()
        assertThat(feature.precomputedRequestFactory.sendsFlagSelection).isFalse()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            "flagSelection was not sent (too_many_values: each list accepts at most 31 values). " +
                "Loading the full flag configuration."
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.TELEMETRY,
            "Flag selection dropped",
            onlyOnce = true,
            additionalProperties = mapOf("reason" to "too_many_values")
        )
    }

    @Test
    fun `M recheck served flags W onStarted() { signing on }`(
        @Mock mockApplication: Application,
        @Mock mockClient: DatadogFlagsClient
    ) {
        // Given
        testedFeature = createFeatureWithProcessLifecycleMonitor()
        whenever(mockApplication.applicationInfo) doReturn ApplicationInfo()
        testedFeature.onInitialize(mockApplication)
        testedFeature.getOrRegisterNewClient("client") { mockClient }
        val callbacks = argumentCaptor<ProcessLifecycleMonitor.Callback>()
        verify(mockProcessLifecycleMonitor).addCallback(callbacks.capture())

        // When
        callbacks.firstValue.onStarted()

        // Then
        verify(mockProcessLifecycleMonitorProvider).invoke(mockApplication)
        verify(mockClient).checkServedFlags()
    }

    @Test
    fun `M not register lifecycle callbacks W onInitialize() { signing off }`(
        @Mock mockApplication: Application
    ) {
        // Given
        whenever(mockApplication.applicationInfo) doReturn ApplicationInfo()

        // When
        testedFeature.onInitialize(mockApplication)

        // Then
        verifyNoInteractions(mockProcessLifecycleMonitorProvider, mockProcessLifecycleMonitor)
        verify(mockApplication, never()).registerActivityLifecycleCallbacks(any())
    }

    @Test
    fun `M not register lifecycle callbacks W onInitialize() { context is not an Application }`() {
        // Given
        testedFeature = createFeatureWithProcessLifecycleMonitor()

        // When
        testedFeature.onInitialize(mockContext)

        // Then
        verifyNoInteractions(mockProcessLifecycleMonitorProvider, mockProcessLifecycleMonitor)
    }

    @Test
    fun `M stop clients and remove the lifecycle callback W onStop()`(
        @Mock mockApplication: Application,
        @Mock mockClient: DatadogFlagsClient
    ) {
        // Given
        testedFeature = createFeatureWithProcessLifecycleMonitor()
        whenever(mockApplication.applicationInfo) doReturn ApplicationInfo()
        testedFeature.onInitialize(mockApplication)
        testedFeature.getOrRegisterNewClient("client") { mockClient }
        val callbacks = argumentCaptor<ProcessLifecycleMonitor.Callback>()
        verify(mockProcessLifecycleMonitor).addCallback(callbacks.capture())

        // When
        testedFeature.onStop()

        // Then
        verify(mockClient).stop()
        verify(mockProcessLifecycleMonitor).removeCallback(callbacks.firstValue)
        verify(mockApplication, never()).unregisterActivityLifecycleCallbacks(any())
    }

    @Test
    fun `M replace the lifecycle callback W onStop() + onInitialize()`(
        @Mock mockApplication: Application
    ) {
        // Given
        testedFeature = createFeatureWithProcessLifecycleMonitor()
        whenever(mockApplication.applicationInfo) doReturn ApplicationInfo()
        testedFeature.onInitialize(mockApplication)

        // When
        testedFeature.onStop()
        testedFeature.onInitialize(mockApplication)

        // Then
        val callbacks = argumentCaptor<ProcessLifecycleMonitor.Callback>()
        verify(mockProcessLifecycleMonitor, times(2)).addCallback(callbacks.capture())
        assertThat(callbacks.secondValue).isNotSameAs(callbacks.firstValue)
        verify(mockProcessLifecycleMonitor).removeCallback(callbacks.firstValue)
        verify(mockProcessLifecycleMonitor, never()).removeCallback(callbacks.secondValue)
    }

    @Test
    fun `M preserve the other core lifecycle callback W onStop()`(
        @Mock mockApplication: Application,
        @Mock mockOtherSdkCore: FeatureSdkCore,
        @Mock mockClient: DatadogFlagsClient
    ) {
        // Given
        whenever(mockApplication.applicationInfo) doReturn ApplicationInfo()
        whenever(mockOtherSdkCore.internalLogger) doReturn mockInternalLogger
        val timeProvider = mockSdkCore.timeProvider
        whenever(mockOtherSdkCore.timeProvider) doReturn timeProvider
        testedFeature = createFeatureWithProcessLifecycleMonitor()
        val otherFeature = createFeatureWithProcessLifecycleMonitor(mockOtherSdkCore)
        testedFeature.onInitialize(mockApplication)
        otherFeature.onInitialize(mockApplication)
        otherFeature.getOrRegisterNewClient("client") { mockClient }
        val callbacks = argumentCaptor<ProcessLifecycleMonitor.Callback>()
        verify(mockProcessLifecycleMonitor, times(2)).addCallback(callbacks.capture())

        // When
        testedFeature.onStop()

        // Then
        verify(mockProcessLifecycleMonitor).removeCallback(callbacks.firstValue)
        verify(mockProcessLifecycleMonitor, never()).removeCallback(callbacks.secondValue)
        verifyNoInteractions(mockClient)
    }

    @Test
    fun `M reset dataWriter to NoOp W onStop`() {
        // Given
        testedFeature.onInitialize(mockContext) // Initialize with real dataWriter
        assertThat(testedFeature.dataWriter).isInstanceOf(ExposureEventRecordWriter::class.java)

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.dataWriter).isInstanceOf(NoOpRecordWriter::class.java)
    }

    @Test
    fun `M isolate timeout actions W initializationTimeoutScheduler() { first action blocks }`() {
        // Given
        val executors = mutableListOf<ScheduledThreadPoolExecutor>()
        whenever(mockSdkCore.createScheduledExecutorService(any())).thenAnswer {
            ScheduledThreadPoolExecutor(1).also { executor -> executors += executor }
        }
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondCompleted = CountDownLatch(1)

        try {
            testedFeature.initializationTimeoutScheduler.schedule(0) {
                firstStarted.countDown()
                releaseFirst.await(1, TimeUnit.SECONDS)
            }
            assertThat(firstStarted.await(1, TimeUnit.SECONDS)).isTrue()

            // When
            testedFeature.initializationTimeoutScheduler.schedule(0) {
                secondCompleted.countDown()
            }

            // Then
            assertThat(secondCompleted.await(250, TimeUnit.MILLISECONDS)).isTrue()
        } finally {
            releaseFirst.countDown()
            executors.forEach { it.shutdownNow() }
        }
    }

    @Test
    fun `M use one executor W ageCheckScheduler() { several timers }`() {
        // Given
        val executor = ScheduledThreadPoolExecutor(1)
        whenever(mockSdkCore.createScheduledExecutorService("flags-age-check")) doReturn executor

        try {
            // When
            val cancelFirst = testedFeature.ageCheckScheduler.schedule(60_000) {}
            testedFeature.ageCheckScheduler.schedule(60_000) {}
            cancelFirst()

            // Then
            verify(mockSdkCore).createScheduledExecutorService("flags-age-check")
            assertThat(executor.queue).hasSize(1)
            assertThat(executor.isShutdown).isFalse()
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `M not cancel running task W ageCheckScheduler() { timer replaced while it runs }`() {
        // Given
        val executionError = AtomicReference<Throwable?>()
        val executor = object : ScheduledThreadPoolExecutor(1) {
            override fun afterExecute(runnable: Runnable, throwable: Throwable?) {
                super.afterExecute(runnable, throwable)
                executionError.set(
                    throwable ?: runCatching { (runnable as Future<*>).get() }.exceptionOrNull()
                )
            }
        }
        whenever(mockSdkCore.createScheduledExecutorService("flags-age-check")) doReturn executor
        val timerStarted = CountDownLatch(1)
        val releaseTimer = CountDownLatch(1)
        val timerCompleted = CountDownLatch(1)

        try {
            val cancelTimer = testedFeature.ageCheckScheduler.schedule(0) {
                timerStarted.countDown()
                releaseTimer.await(1, TimeUnit.SECONDS)
                timerCompleted.countDown()
            }
            check(timerStarted.await(1, TimeUnit.SECONDS))

            // When
            cancelTimer()
            releaseTimer.countDown()

            // Then
            assertThat(timerCompleted.await(1, TimeUnit.SECONDS)).isTrue()
            executor.shutdown()
            assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue()
            assertThat(executionError.get()).isNull()
        } finally {
            releaseTimer.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `M shut down the expireAfter executor W onStop()`() {
        // Given
        val executor = ScheduledThreadPoolExecutor(1)
        whenever(mockSdkCore.createScheduledExecutorService("flags-age-check")) doReturn executor
        testedFeature.ageCheckScheduler.schedule(60_000) {}

        try {
            // When
            testedFeature.onStop()

            // Then
            assertThat(executor.isShutdown).isTrue()
            assertThat(executor.queue).isEmpty()
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `M create no executor W ageCheckScheduler() { feature stopped }`() {
        // Given
        testedFeature.onStop()

        // When
        val cancel = testedFeature.ageCheckScheduler.schedule(60_000) {}

        // Then
        verify(mockSdkCore, never()).createScheduledExecutorService(any())
        assertDoesNotThrow { cancel() }
    }

    @Test
    fun `M create an executor W ageCheckScheduler() { feature restarted }`() {
        // Given
        val executor = ScheduledThreadPoolExecutor(1)
        whenever(mockSdkCore.createScheduledExecutorService("flags-age-check")) doReturn executor
        testedFeature.onInitialize(mockContext)
        testedFeature.onStop()
        testedFeature.onInitialize(mockContext)

        try {
            // When
            testedFeature.ageCheckScheduler.schedule(60_000) {}

            // Then
            assertThat(executor.queue).hasSize(1)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `M remove scheduled task W initializationTimeoutScheduler() { timeout is canceled }`() {
        // Given
        val executor = ScheduledThreadPoolExecutor(1)
        whenever(mockSdkCore.createScheduledExecutorService(any())) doReturn executor

        try {
            val cancelTimeout = testedFeature.initializationTimeoutScheduler.schedule(60_000) {}

            // When
            cancelTimeout()

            // Then
            assertThat(executor.queue).isEmpty()
            assertThat(executor.isShutdown).isTrue()
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `M release executor threads W initializationTimeoutScheduler() { multiple clients finish or time out }`() {
        // Given
        val clientCount = 20
        val executors = mutableListOf<ScheduledThreadPoolExecutor>()
        whenever(mockSdkCore.createScheduledExecutorService(any())).thenAnswer {
            ScheduledThreadPoolExecutor(1).also { executor -> executors += executor }
        }
        val timedOutClients = CountDownLatch(clientCount / 2)

        try {
            val cancellations = List(clientCount / 2) {
                testedFeature.initializationTimeoutScheduler.schedule(60_000) {}
            }
            repeat(clientCount / 2) {
                testedFeature.initializationTimeoutScheduler.schedule(1) {
                    timedOutClients.countDown()
                }
            }

            // When
            cancellations.forEach { it() }

            // Then
            assertThat(timedOutClients.await(1, TimeUnit.SECONDS)).isTrue()
            assertThat(executors).hasSize(clientCount)
            executors.forEach { executor ->
                assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue()
                assertThat(executor.queue).isEmpty()
            }
        } finally {
            executors.forEach { it.shutdownNow() }
        }
    }

    @Test
    fun `M not cancel running task W initializationTimeoutScheduler() { completion races timeout }`() {
        // Given
        val executionError = AtomicReference<Throwable?>()
        val executor = object : ScheduledThreadPoolExecutor(1) {
            override fun afterExecute(runnable: Runnable, throwable: Throwable?) {
                super.afterExecute(runnable, throwable)
                executionError.set(
                    throwable ?: runCatching { (runnable as Future<*>).get() }.exceptionOrNull()
                )
            }
        }
        whenever(mockSdkCore.createScheduledExecutorService(any())) doReturn executor
        val timeoutStarted = CountDownLatch(1)
        val releaseTimeout = CountDownLatch(1)
        val timeoutCompleted = CountDownLatch(1)

        try {
            val cancelTimeout = testedFeature.initializationTimeoutScheduler.schedule(0) {
                timeoutStarted.countDown()
                releaseTimeout.await(1, TimeUnit.SECONDS)
                timeoutCompleted.countDown()
            }
            check(timeoutStarted.await(1, TimeUnit.SECONDS))

            // When
            cancelTimeout()
            releaseTimeout.countDown()

            // Then
            assertThat(timeoutCompleted.await(1, TimeUnit.SECONDS)).isTrue()
            assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue()
            assertThat(executionError.get()).isNull()
        } finally {
            releaseTimeout.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `M execute pending timeout W onStop()`() {
        // Given
        val executor = ScheduledThreadPoolExecutor(1)
        whenever(mockSdkCore.createScheduledExecutorService(any())) doReturn executor
        val timeoutCompleted = CountDownLatch(1)
        testedFeature.initializationTimeoutScheduler.schedule(100) {
            timeoutCompleted.countDown()
        }

        // When
        testedFeature.onStop()

        // Then
        assertThat(timeoutCompleted.await(1, TimeUnit.SECONDS)).isTrue()
    }

    // endregion

    // region Graceful Mode Policy

    @Test
    fun `M log through internalLogger W logErrorWithPolicy() { release build }`() {
        // Given - release build (not debuggable)
        val releaseAppInfo = ApplicationInfo()
        val releaseContext = mock<Context>()
        whenever(releaseContext.applicationInfo).thenReturn(releaseAppInfo)
        val config = FlagsConfiguration.Builder().build()
        testedFeature = FlagsFeature(mockSdkCore, config)
        testedFeature.onInitialize(releaseContext)

        // When
        testedFeature.logErrorWithPolicy("test message", InternalLogger.Level.ERROR)

        // Then
        argumentCaptor<() -> String> {
            verify(mockInternalLogger).log(
                eq(InternalLogger.Level.ERROR),
                eq(InternalLogger.Target.USER),
                capture(),
                eq(null),
                eq(false),
                eq(null)
            )
            assertThat(firstValue()).isEqualTo("[Datadog Flags] test message")
        }
    }

    @Test
    fun `M log through internalLogger W logErrorWithPolicy() { release build, gracefulModeEnabled false }`() {
        // Given - release build should ignore gracefulModeEnabled setting
        val releaseAppInfo = ApplicationInfo()
        val releaseContext = mock<Context>()
        whenever(releaseContext.applicationInfo).thenReturn(releaseAppInfo)
        val config = FlagsConfiguration.Builder()
            .gracefulModeEnabled(false)
            .build()
        testedFeature = FlagsFeature(mockSdkCore, config)
        testedFeature.onInitialize(releaseContext)

        // When
        testedFeature.logErrorWithPolicy("test message", InternalLogger.Level.ERROR)

        // Then - should still use graceful policy, not crash
        argumentCaptor<() -> String> {
            verify(mockInternalLogger).log(
                eq(InternalLogger.Level.ERROR),
                eq(InternalLogger.Target.USER),
                capture(),
                eq(null),
                eq(false),
                eq(null)
            )
            assertThat(firstValue()).isEqualTo("[Datadog Flags] test message")
        }
    }

    @Test
    fun `M log to Android Logcat W logErrorWithPolicy() { debug build, graceful enabled }`() {
        // Given - debug build with gracefulModeEnabled=true
        val debugAppInfo = ApplicationInfo().apply { flags = ApplicationInfo.FLAG_DEBUGGABLE }
        val debugContext = mock<Context>()
        whenever(debugContext.applicationInfo).thenReturn(debugAppInfo)
        val config = FlagsConfiguration.Builder()
            .gracefulModeEnabled(true)
            .build()
        testedFeature = FlagsFeature(mockSdkCore, config)
        testedFeature.onInitialize(debugContext)

        // When
        testedFeature.logErrorWithPolicy("test message", InternalLogger.Level.ERROR)

        // Then - uses android.util.Log.e which can't be easily verified in unit tests
        // Just verify it doesn't crash and doesn't use internalLogger
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M crash W logErrorWithPolicy() { debug build, graceful disabled, shouldCrash true }`() {
        // Given - debug build with strict mode
        val debugAppInfo = ApplicationInfo().apply { flags = ApplicationInfo.FLAG_DEBUGGABLE }
        val debugContext = mock<Context>()
        whenever(debugContext.applicationInfo).thenReturn(debugAppInfo)
        val config = FlagsConfiguration.Builder()
            .gracefulModeEnabled(false)
            .build()
        testedFeature = FlagsFeature(mockSdkCore, config)
        testedFeature.onInitialize(debugContext)

        // When/Then
        assertThrows<IllegalStateException> {
            testedFeature.logErrorWithPolicy(
                "test message",
                InternalLogger.Level.ERROR,
                shouldCrashInStrict = true
            )
        }
    }

    @Test
    fun `M log to Android Logcat W logErrorWithPolicy() { debug build, graceful disabled, shouldCrash false }`() {
        // Given - debug build with strict mode but shouldCrashInStrict=false
        val debugAppInfo = ApplicationInfo().apply { flags = ApplicationInfo.FLAG_DEBUGGABLE }
        val debugContext = mock<Context>()
        whenever(debugContext.applicationInfo).thenReturn(debugAppInfo)
        val config = FlagsConfiguration.Builder()
            .gracefulModeEnabled(false)
            .build()
        testedFeature = FlagsFeature(mockSdkCore, config)
        testedFeature.onInitialize(debugContext)

        // When
        assertDoesNotThrow {
            testedFeature.logErrorWithPolicy(
                "test message",
                InternalLogger.Level.ERROR,
                shouldCrashInStrict = false
            )
        }

        verifyNoInteractions(mockInternalLogger)
    }

    // endregion

    // region General

    @Test
    fun `M have correct feature name W constructor`() {
        // Then
        assertThat(testedFeature.name).isEqualTo(FLAGS_FEATURE_NAME)
    }

    // endregion

    private fun createFeatureWithProcessLifecycleMonitor(sdkCore: FeatureSdkCore = mockSdkCore) = FlagsFeature(
        sdkCore,
        FlagsConfiguration.Builder()
            .experimentalResponseSigning(ResponseSigningMode.OBSERVE)
            .build()
            .copy(responseSigningFactory = mockResponseSigningFactory),
        processLifecycleMonitorProvider = mockProcessLifecycleMonitorProvider
    )

    companion object {
        @JvmStatic
        fun selectionsWithoutValues() = listOf(
            Arguments.of("empty lists", emptyList<String>(), emptyList<String>()),
            Arguments.of("whitespace-only values", listOf(" ", "\u3000"), listOf("")),
            Arguments.of("null lists", null, null)
        )
    }
}
