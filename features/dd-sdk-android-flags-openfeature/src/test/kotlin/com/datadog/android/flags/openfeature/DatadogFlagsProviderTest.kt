/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

// doNothing() (used inside lenient().apply { ... } below) confuses detekt's UnusedImports usage tracking
@file:Suppress("UnusedImports")

package com.datadog.android.flags.openfeature

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.DatadogFlagTelemetryClient
import com.datadog.android.flags.DatadogOpenFeatureResolution
import com.datadog.android.flags.EvaluationContextCallback
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsInitializationTimeoutException
import com.datadog.android.flags.FlagsInvalidContextException
import com.datadog.android.flags.FlagsStateListener
import com.datadog.android.flags.StateObservable
import com.datadog.android.flags.internal.model.DatadogEvaluationMetadata
import com.datadog.android.flags.internal.model.ExtendedEvaluationDetails
import com.datadog.android.flags.internal.model.ExtendedEvaluationDetailsWire
import com.datadog.android.flags.internal.model.ExtendedEvaluationDetailsWireEncoder
import com.datadog.android.flags.internal.model.ParentFlagEvaluationDetailsWire
import com.datadog.android.flags.internal.model.RoutedFeatureMaps
import com.datadog.android.flags.internal.model.TelemetryDetailLevel
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.flags.model.ResolutionReason
import com.datadog.android.flags.openfeature.internal.exposure.DatadogTelemetryHook
import com.datadog.android.flags.openfeature.internal.toDatadogFlagEvaluationDetails
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.internal.utils.DDCoreStateHolder
import com.datadog.tools.unit.forge.BaseConfigurator
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.Hook
import dev.openfeature.kotlin.sdk.HookContext
import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.OpenFeatureStatus
import dev.openfeature.kotlin.sdk.Value
import dev.openfeature.kotlin.sdk.events.OpenFeatureProviderEvents
import dev.openfeature.kotlin.sdk.exceptions.OpenFeatureError
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.isA
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.lang.management.ManagementFactory
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import dev.openfeature.kotlin.sdk.EvaluationContext as OpenFeatureEvaluationContext
import dev.openfeature.kotlin.sdk.exceptions.ErrorCode as OpenFeatureErrorCode

private const val PROVIDER_EVALUATED_AT_MS = 1_234L

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.STRICT_STUBS)
@ForgeConfiguration(BaseConfigurator::class)
internal class DatadogFlagsProviderTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M keep provider recoverable W client enters Error state {OpenFeatureAPI}`() = runTest {
        // Given
        var resolveCalls = 0
        val errorResolution = ResolutionDetails(
            value = false,
            errorCode = ErrorCode.PROVIDER_NOT_READY,
            reason = ResolutionReason.ERROR
        )
        lenient().whenever(mockFlagsClient.resolve("flag", false)).doAnswer {
            resolveCalls++
            errorResolution
        }

        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = ImmutableContext(targetingKey = "user-123"),
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        // When
        checkNotNull(capturedStateListener)
            .onStateChanged(FlagsClientState.Error(RuntimeException("Network request failed")))
        testScheduler.runCurrent()
        val errorStatus = OpenFeatureAPI.getStatus()
        val details = OpenFeatureAPI.getClient().getBooleanDetails("flag", false)
        OpenFeatureAPI.setEvaluationContextAndWait(ImmutableContext(targetingKey = "user-456"))

        // Then
        assertThat(errorStatus).isInstanceOf(OpenFeatureStatus.Error::class.java)
        assertThat((errorStatus as OpenFeatureStatus.Error).error)
            .isInstanceOf(OpenFeatureError.GeneralError::class.java)
            .hasMessage("Network request failed")
        assertThat(resolveCalls).isEqualTo(1)
        assertThat(details.value).isFalse()
        assertThat(details.errorCode).isEqualTo(OpenFeatureErrorCode.PROVIDER_NOT_READY)
        assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Ready)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M report InvalidContextError W client enters Error state {invalid opt-out timestamp}`() = runTest {
        // Given
        val cause = mock<FlagsInvalidContextException> { on { message } doReturn "Invalid opt-out timestamp" }

        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = ImmutableContext(targetingKey = "user-123"),
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        // When
        checkNotNull(capturedStateListener).onStateChanged(FlagsClientState.Error(cause))
        testScheduler.runCurrent()

        // Then
        val errorStatus = OpenFeatureAPI.getStatus()
        assertThat(errorStatus).isInstanceOf(OpenFeatureStatus.Error::class.java)
        assertThat((errorStatus as OpenFeatureStatus.Error).error)
            .isInstanceOf(OpenFeatureError.InvalidContextError::class.java)
            .hasMessage("Invalid opt-out timestamp")
    }

    @Mock
    lateinit var mockFlagsClient: FlagsClient

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockStateObservable: StateObservable

    @Mock
    lateinit var mockDelayedContext: OpenFeatureEvaluationContext

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    private lateinit var provider: DatadogFlagsProvider
    private var capturedStateListener: FlagsStateListener? = null

    @BeforeEach
    @Suppress("UnnecessaryApply") // lenient()'s pending-stub marker must consume the same mock invocation it wraps
    fun setUp() {
        // Use lenient stubbings for mocks that are conditionally used across different tests
        lenient().whenever(mockTimeProvider.getDeviceTimestampMillis()).thenReturn(PROVIDER_EVALUATED_AT_MS)
        lenient().whenever(mockFlagsClient.state).thenReturn(mockStateObservable)

        lenient().whenever(mockStateObservable.addListener(any())).doAnswer {
            capturedStateListener = it.getArgument(0)
        }

        lenient().apply { doNothing().whenever(mockStateObservable).removeListener(any()) }

        lenient().whenever(mockStateObservable.getCurrentState()).thenReturn(FlagsClientState.NotReady)

        lenient().whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            val callback = invocation.getArgument<EvaluationContextCallback?>(1)
            callback?.onSuccess()
            Unit
        }

        provider = DatadogFlagsProvider.wrap(
            mockFlagsClient,
            mockInternalLogger,
            timeProvider = mockTimeProvider
        )
    }

    @AfterEach
    fun `tear down`() = runTest {
        OpenFeatureAPI.clearHooks()
        OpenFeatureAPI.shutdown()
    }

    @Test
    fun `M return provider metadata W metadata()`() {
        // When
        val metadata = provider.metadata

        // Then
        assertThat(metadata.name).isEqualTo("Datadog Feature Flags Provider")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M finish initialization W observer registration races native registration`(
        evaluateFromListener: Boolean
    ) {
        // Given
        val observerEntered = CountDownLatch(1)
        val nativeRegistrationEntered = CountDownLatch(1)
        val observerFinished = CountDownLatch(1)
        val initializationFinished = CountDownLatch(1)
        val failures = ConcurrentLinkedQueue<Throwable>()
        if (evaluateFromListener) {
            whenever(mockFlagsClient.resolve("flag", false)).thenReturn(ResolutionDetails(value = true))
        }
        val stateHolder = DDCoreStateHolder
            .create<FlagsClientState, FlagsStateListener>(FlagsClientState.NotReady) { state ->
                observerEntered.countDown()
                check(nativeRegistrationEntered.await(5, TimeUnit.SECONDS))
                if (evaluateFromListener && state == FlagsClientState.NotReady) {
                    provider.getBooleanEvaluation("flag", false, null)
                }
                onStateChanged(state)
            }
        val observable = object : StateObservable {
            override fun getCurrentState(): FlagsClientState = stateHolder.currentState
            override fun addListener(listener: FlagsStateListener) = stateHolder.addListener(listener)
            override fun removeListener(listener: FlagsStateListener) = stateHolder.removeListener(listener)
        }
        whenever(mockFlagsClient.state).thenReturn(observable)
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            nativeRegistrationEntered.countDown()
            stateHolder.updateState(FlagsClientState.Reconciling)
            invocation.getArgument<EvaluationContextCallback>(1).onSuccess()
        }
        val observer = Thread {
            try {
                runBlocking { withTimeout(3000) { provider.observe().first() } }
            } catch (timeout: TimeoutCancellationException) {
                // The initial NotReady and Reconciling states intentionally produce no event.
            } catch (error: Throwable) {
                failures.add(error)
            } finally {
                observerFinished.countDown()
            }
        }.apply {
            isDaemon = true
            name = "crucible-observer"
        }
        val initializer = Thread {
            try {
                runBlocking { provider.initialize(ImmutableContext(targetingKey = "subject")) }
            } catch (error: Throwable) {
                failures.add(error)
            } finally {
                initializationFinished.countDown()
            }
        }.apply {
            isDaemon = true
            name = "crucible-initializer"
        }

        // When
        observer.start()
        assertThat(observerEntered.await(5, TimeUnit.SECONDS)).isTrue()
        initializer.start()
        val completed = initializationFinished.await(5, TimeUnit.SECONDS)

        // Then
        if (!completed) {
            println(
                ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)
                    .filter { it.threadName.startsWith("crucible-") }.joinToString("\n")
            )
        }
        assertThat(completed).describedAs("initialization must not deadlock with observer registration").isTrue()
        assertThat(observerFinished.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(failures).isEmpty()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @ParameterizedTest
    @EnumSource(PublicationCompletion::class)
    fun `M release queued publications W registration completes`(completion: PublicationCompletion) = runTest {
        // Given
        val events = CopyOnWriteArrayList<OpenFeatureProviderEvents>()
        val context = ImmutableContext(targetingKey = "subject")
        OpenFeatureAPI.setProviderAndWait(
            provider,
            initialContext = context,
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        whenever(mockFlagsClient.resolve("flag", false)).thenReturn(ResolutionDetails(value = true))
        val observation = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            provider.observe().collect { events += it }
        }
        val listener = checkNotNull(capturedStateListener)
        val registrationEntered = CountDownLatch(1)
        val releaseRegistration = CountDownLatch(1)
        val registrationFinished = CountDownLatch(1)
        val publicationsFinished = CountDownLatch(1)
        val failures = ConcurrentLinkedQueue<Throwable>()
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            registrationEntered.countDown()
            check(releaseRegistration.await(10, TimeUnit.SECONDS))
            if (completion == PublicationCompletion.FAILURE) error("Synthetic registration failure")
            invocation.getArgument<EvaluationContextCallback>(1).onSuccess()
        }
        val initializer = Thread {
            try {
                runBlocking { provider.onContextSet(context, context) }
            } catch (error: Throwable) {
                failures.add(error)
            } finally {
                registrationFinished.countDown()
            }
        }.apply { isDaemon = true }
        val publisher = Thread {
            try {
                assertThat(OpenFeatureAPI.getClient().getBooleanValue("flag", false)).isTrue()
                listener.onStateChanged(FlagsClientState.Stale)
                listener.onStateChanged(FlagsClientState.Ready)
            } catch (error: Throwable) {
                failures.add(error)
            } finally {
                publicationsFinished.countDown()
            }
        }.apply { isDaemon = true }

        // When
        initializer.start()
        try {
            assertThat(registrationEntered.await(5, TimeUnit.SECONDS)).isTrue()
            publisher.start()
            assertThat(publicationsFinished.await(5, TimeUnit.SECONDS)).isTrue()
            if (completion == PublicationCompletion.CANCEL_OBSERVATION) observation.cancel()
            testScheduler.runCurrent()
        } finally {
            releaseRegistration.countDown()
        }
        assertThat(registrationFinished.await(5, TimeUnit.SECONDS)).isTrue()
        testScheduler.runCurrent()

        // Then
        if (completion == PublicationCompletion.CANCEL_OBSERVATION) {
            assertThat(events).isEmpty()
            verify(mockStateObservable).removeListener(listener)
        } else {
            assertThat(events).containsExactly(
                OpenFeatureProviderEvents.ProviderStale,
                OpenFeatureProviderEvents.ProviderReady
            )
        }
        if (completion == PublicationCompletion.FAILURE) {
            assertThat(failures.single()).isInstanceOf(IllegalStateException::class.java)
            whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
                invocation.getArgument<EvaluationContextCallback>(1).onSuccess()
            }
            provider.onContextSet(context, context)
        } else {
            assertThat(failures).isEmpty()
        }
    }

    enum class PublicationCompletion { SUCCESS, FAILURE, CANCEL_OBSERVATION }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M admit latest global context W older callback enters provider last`() = runTest {
        // Given
        val oldComparisonEntered = CountDownLatch(1)
        val releaseOldComparison = CountDownLatch(1)
        val latestConversionEntered = CountDownLatch(1)
        val releaseLatestConversion = CountDownLatch(1)
        val olderFinished = CountDownLatch(1)
        val latestFinished = CountDownLatch(1)
        val registrations = CopyOnWriteArrayList<String>()
        val failures = ConcurrentLinkedQueue<Throwable>()
        val older = ImmutableContext(targetingKey = "older")
        val initial = object : OpenFeatureEvaluationContext by ImmutableContext(targetingKey = "initial") {
            override fun equals(other: Any?): Boolean {
                if (other === older) {
                    oldComparisonEntered.countDown()
                    check(releaseOldComparison.await(10, TimeUnit.SECONDS))
                }
                return this === other
            }
            override fun hashCode(): Int = System.identityHashCode(this)
        }
        val latest = object : OpenFeatureEvaluationContext by ImmutableContext(targetingKey = "latest") {
            override fun asMap(): Map<String, Value> {
                latestConversionEntered.countDown()
                check(releaseLatestConversion.await(10, TimeUnit.SECONDS))
                return emptyMap()
            }
            override fun equals(other: Any?): Boolean = this === other
            override fun hashCode(): Int = System.identityHashCode(this)
        }
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            registrations += invocation.getArgument<EvaluationContext>(0).targetingKey
            invocation.getArgument<EvaluationContextCallback>(1).onSuccess()
        }
        whenever(mockFlagsClient.resolve("flag", false)).thenReturn(ResolutionDetails(value = true))
        OpenFeatureAPI.setProviderAndWait(
            provider,
            initialContext = initial,
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        val olderThread = Thread {
            try {
                runBlocking { OpenFeatureAPI.setEvaluationContextAndWait(older) }
            } catch (error: Throwable) {
                failures.add(error)
            } finally {
                olderFinished.countDown()
            }
        }.apply { isDaemon = true }
        val latestThread = Thread {
            try {
                runBlocking { OpenFeatureAPI.setEvaluationContextAndWait(latest) }
            } catch (error: Throwable) {
                failures.add(error)
            } finally {
                latestFinished.countDown()
            }
        }.apply { isDaemon = true }

        try {
            // When
            olderThread.start()
            assertThat(oldComparisonEntered.await(5, TimeUnit.SECONDS)).isTrue()
            latestThread.start()
            assertThat(latestConversionEntered.await(5, TimeUnit.SECONDS)).isTrue()
            releaseOldComparison.countDown()
            assertThat(olderFinished.await(5, TimeUnit.SECONDS)).isTrue()
            releaseLatestConversion.countDown()
            assertThat(latestFinished.await(5, TimeUnit.SECONDS)).isTrue()
            val details = OpenFeatureAPI.getClient().getBooleanDetails("flag", false)

            // Then
            assertThat(failures).isEmpty()
            assertThat(OpenFeatureAPI.getEvaluationContext()).isSameAs(latest)
            assertThat(registrations)
                .describedAs(
                    "status=%s; value=%s; error=%s",
                    OpenFeatureAPI.getStatus(),
                    details.value,
                    details.errorCode
                )
                .containsExactly("initial", "latest")
            assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Ready)
            assertThat(details.value).isTrue()
            assertThat(details.errorCode).isNull()
        } finally {
            releaseOldComparison.countDown()
            releaseLatestConversion.countDown()
        }
    }

    @Test
    fun `M return the final Datadog telemetry hook W hooks()`() {
        // When
        val hooks = provider.hooks

        // Then
        assertThat(hooks).singleElement().isInstanceOf(DatadogTelemetryHook::class.java)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M skip parent metadata W lifecycle {non-Datadog client}`() = runTest {
        // Given
        whenever(mockFlagsClient.resolve("flag", false)).thenReturn(
            ResolutionDetails(
                value = true,
                flagMetadata = mapOf(DatadogEvaluationMetadata.EXTENDED_EVALUATION_DETAILS to "not-json")
            )
        )
        OpenFeatureAPI.setProviderAndWait(
            provider,
            ImmutableContext(targetingKey = "subject"),
            UnconfinedTestDispatcher(testScheduler)
        )

        // When
        val result = OpenFeatureAPI.getClient().getBooleanDetails("flag", false)

        // Then
        assertThat(result.value).isTrue()
        verifyNoInteractions(mockInternalLogger)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M preserve value and report error to final hook W lifecycle {application after hook fails}`() = runTest {
        // Given
        val telemetryClient = mock<DatadogFlagTelemetryClient>()
        val lifecycle = mutableListOf<String>()
        doAnswer {
            lifecycle += "finally"
            null
        }.whenever(telemetryClient).processOpenFeatureTelemetry(any(), any())
        whenever(telemetryClient.resolveForOpenFeature("flag", false)).thenReturn(
            DatadogOpenFeatureResolution(
                ResolutionDetails(
                    value = true,
                    variant = "variant",
                    reason = ResolutionReason.TARGETING_MATCH,
                    flagMetadata = mapOf(
                        "allocationKey" to "allocation",
                        "__dd_do_log" to true,
                        "__dd_exposure_cache_hit" to false
                    )
                )
            )
        )
        provider = DatadogFlagsProvider.wrap(mockFlagsClient, mockInternalLogger, telemetryClient)
        OpenFeatureAPI.addHooks(
            listOf(
                object : Hook<Boolean> {
                    override fun after(
                        ctx: HookContext<Boolean>,
                        details: FlagEvaluationDetails<Boolean>,
                        hints: Map<String, Any>
                    ) {
                        lifecycle += "after"
                        error("application hook failed")
                    }
                }
            )
        )
        OpenFeatureAPI.setProviderAndWait(
            provider,
            ImmutableContext(targetingKey = "subject"),
            UnconfinedTestDispatcher(testScheduler)
        )

        // When
        val result = OpenFeatureAPI.getClient().getBooleanDetails("flag", false)

        // Then
        val detailsCaptor = argumentCaptor<ExtendedEvaluationDetails<*>>()
        verify(telemetryClient).processOpenFeatureTelemetry(detailsCaptor.capture(), isA())
        assertThat(lifecycle).containsExactly("after", "finally")
        assertThat(result.value).isTrue()
        assertThat(result.errorCode).isEqualTo(OpenFeatureErrorCode.GENERAL)
        assertThat(detailsCaptor.firstValue.root.value).isEqualTo(true)
        assertThat(detailsCaptor.firstValue.root.errorCode).isEqualTo(ErrorCode.GENERAL)
        assertThat(detailsCaptor.firstValue.root.exposureCacheHit).isFalse()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M retain ordered parent evaluations W lifecycle {application after hook fails}`() = runTest {
        // Given
        val telemetryClient = mock<DatadogFlagTelemetryClient>()
        whenever(telemetryClient.processOpenFeatureTelemetry(any(), any())).thenReturn(null)
        val evaluatedAtMs = 123L
        val envelope = checkNotNull(
            ExtendedEvaluationDetailsWireEncoder.encode(
                ExtendedEvaluationDetailsWire(
                    parentEvaluations = listOf(
                        parentWire("first", cacheHit = false),
                        parentWire("second", cacheHit = true)
                    )
                )
            )
        )
        whenever(telemetryClient.resolveForOpenFeature("flag", false)).thenReturn(
            DatadogOpenFeatureResolution(
                ResolutionDetails(
                    value = true,
                    variant = "root-variant",
                    reason = ResolutionReason.TARGETING_MATCH,
                    flagMetadata = mapOf(
                        DatadogEvaluationMetadata.EXTENDED_EVALUATION_DETAILS to envelope,
                        DatadogEvaluationMetadata.EVALUATION_TIMESTAMP to evaluatedAtMs,
                        DatadogEvaluationMetadata.EVALUATIONS_POLICY to TelemetryDetailLevel.FULL.name,
                        DatadogEvaluationMetadata.EXPOSURES_POLICY to TelemetryDetailLevel.FULL.name,
                        DatadogEvaluationMetadata.EXPOSURE_CACHE_HIT to false
                    )
                ),
                EvaluationContext("assignment-subject")
            )
        )
        provider = DatadogFlagsProvider.wrap(mockFlagsClient, mockInternalLogger, telemetryClient)
        OpenFeatureAPI.addHooks(
            listOf(
                object : Hook<Boolean> {
                    override fun after(
                        ctx: HookContext<Boolean>,
                        details: FlagEvaluationDetails<Boolean>,
                        hints: Map<String, Any>
                    ) = error("application hook failed")
                }
            )
        )
        OpenFeatureAPI.setProviderAndWait(
            provider,
            ImmutableContext(targetingKey = "hook-subject"),
            UnconfinedTestDispatcher(testScheduler)
        )

        // When
        val result = OpenFeatureAPI.getClient().getBooleanDetails("flag", false)

        // Then
        val detailsCaptor = argumentCaptor<ExtendedEvaluationDetails<*>>()
        val contextCaptor = argumentCaptor<EvaluationContext>()
        verify(telemetryClient).processOpenFeatureTelemetry(detailsCaptor.capture(), contextCaptor.capture())
        assertThat(result.errorCode).isEqualTo(OpenFeatureErrorCode.GENERAL)
        assertThat(contextCaptor.firstValue.targetingKey).isEqualTo("assignment-subject")
        assertThat(detailsCaptor.firstValue.parentEvaluations.map { it.flagKey })
            .containsExactly("first", "second")
        assertThat(detailsCaptor.firstValue.parentEvaluations.map { it.evaluatedAtMs })
            .containsOnly(evaluatedAtMs)
        assertThat(detailsCaptor.firstValue.parentEvaluations.map { it.telemetryPolicy.evaluations })
            .containsOnly(TelemetryDetailLevel.FULL)
        assertThat(detailsCaptor.firstValue.parentEvaluations.map { it.exposureCacheHit })
            .containsExactly(false, true)
        assertThat(detailsCaptor.firstValue.root.errorCode).isEqualTo(ErrorCode.GENERAL)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @ParameterizedTest
    @EnumSource(TelemetryDetailLevel::class)
    fun `M preserve root RUM policy matrix W OpenFeature lifecycle`(level: TelemetryDetailLevel) = runTest {
        // Given
        val telemetryClient = mock<DatadogFlagTelemetryClient>()
        val metadata = buildMap<String, Any> {
            if (level == TelemetryDetailLevel.FULL) {
                put(DatadogEvaluationMetadata.OBSERVE_FULL_EVALUATION_DATA, true)
            } else {
                put(DatadogEvaluationMetadata.EVALUATIONS_POLICY, level.name)
            }
            put(DatadogEvaluationMetadata.EXPOSURES_POLICY, TelemetryDetailLevel.NONE.name)
        }
        whenever(telemetryClient.resolveForOpenFeature("flag", false)).thenReturn(
            DatadogOpenFeatureResolution(
                ResolutionDetails(
                    value = true,
                    variant = "variant",
                    reason = ResolutionReason.TARGETING_MATCH,
                    flagMetadata = metadata
                ),
                EvaluationContext("subject")
            )
        )
        provider = DatadogFlagsProvider.wrap(mockFlagsClient, mockInternalLogger, telemetryClient)
        OpenFeatureAPI.setProviderAndWait(
            provider,
            ImmutableContext(targetingKey = "subject"),
            UnconfinedTestDispatcher(testScheduler)
        )

        // When
        OpenFeatureAPI.getClient().getBooleanDetails("flag", false)

        // Then
        val detailsCaptor = argumentCaptor<ExtendedEvaluationDetails<*>>()
        verify(telemetryClient).processOpenFeatureTelemetry(detailsCaptor.capture(), isA())
        assertThat(detailsCaptor.firstValue.root.telemetryPolicy.evaluations).isEqualTo(level)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M restore all routed feature maps W final telemetry hook`(forge: Forge) = runTest {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()
        val routedFeatures = RoutedFeatureMaps(
            publicHook = mapOf(forge.anAlphabeticalString() to forge.anAlphabeticalString()),
            exposureEvent = mapOf(forge.anAlphabeticalString() to forge.aBool()),
            evaluationEvent = mapOf(forge.anAlphabeticalString() to forge.aDouble())
        )
        val telemetryClient = mock<DatadogFlagTelemetryClient>()
        whenever(telemetryClient.resolveForOpenFeature(fakeFlagKey, false)).thenReturn(
            DatadogOpenFeatureResolution(
                details = ResolutionDetails(value = true),
                context = EvaluationContext(forge.anAlphabeticalString()),
                features = routedFeatures
            )
        )
        provider = DatadogFlagsProvider.wrap(mockFlagsClient, mockInternalLogger, telemetryClient)
        OpenFeatureAPI.setProviderAndWait(
            provider,
            ImmutableContext(targetingKey = forge.anAlphabeticalString()),
            UnconfinedTestDispatcher(testScheduler)
        )

        // When
        OpenFeatureAPI.getClient().getBooleanDetails(fakeFlagKey, false)

        // Then
        val detailsCaptor = argumentCaptor<ExtendedEvaluationDetails<*>>()
        verify(telemetryClient).processOpenFeatureTelemetry(detailsCaptor.capture(), isA())
        assertThat(detailsCaptor.firstValue.root.features).isEqualTo(routedFeatures)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M normalize structured value before telemetry W OpenFeature lifecycle`(forge: Forge) = runTest {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()
        val fakeValue = forge.anAlphabeticalString()
        val telemetryClient = mock<DatadogFlagTelemetryClient>()
        whenever(
            telemetryClient.resolveForOpenFeature(
                eq(fakeFlagKey),
                any<Map<String, Any?>>()
            )
        ).thenReturn(
            DatadogOpenFeatureResolution(
                ResolutionDetails(
                    value = mapOf("nested" to listOf(fakeValue, true)),
                    variant = forge.anAlphabeticalString(),
                    reason = ResolutionReason.TARGETING_MATCH
                ),
                EvaluationContext(forge.anAlphabeticalString())
            )
        )
        provider = DatadogFlagsProvider.wrap(mockFlagsClient, mockInternalLogger, telemetryClient)
        OpenFeatureAPI.setProviderAndWait(
            provider,
            ImmutableContext(targetingKey = forge.anAlphabeticalString()),
            UnconfinedTestDispatcher(testScheduler)
        )

        // When
        OpenFeatureAPI.getClient().getObjectDetails(fakeFlagKey, Value.Structure(emptyMap()))

        // Then
        val detailsCaptor = argumentCaptor<ExtendedEvaluationDetails<*>>()
        verify(telemetryClient).processOpenFeatureTelemetry(detailsCaptor.capture(), isA())
        assertThat(detailsCaptor.firstValue.root.value).isEqualTo(
            mapOf("nested" to listOf(fakeValue, true))
        )
    }

    // region Primitive Type Evaluations

    private fun parentWire(flagKey: String, cacheHit: Boolean) = ParentFlagEvaluationDetailsWire(
        flagKey = flagKey,
        value = true,
        variant = "$flagKey-variant",
        reason = ResolutionReason.TARGETING_MATCH.name,
        allocationKey = "$flagKey-allocation",
        serialId = 7L,
        doLog = true,
        isPresentInAssignment = true,
        exposureCacheHit = cacheHit
    )

    @Test
    fun `M delegate to FlagsClient and convert result W getBooleanEvaluation()`(
        forge: Forge,
        @StringForgery flagKey: String,
        @StringForgery variant: String
    ) {
        // Given
        val expectedValue = forge.aBool()
        val defaultValue = forge.aBool()
        val resolution = ResolutionDetails(
            value = expectedValue,
            variant = variant,
            reason = forge.aValueFrom(ResolutionReason::class.java)
        )
        whenever(mockFlagsClient.resolve(flagKey, defaultValue)).thenReturn(resolution)

        // When
        val result = provider.getBooleanEvaluation(flagKey, defaultValue, null)

        // Then
        assertThat(result.value).isEqualTo(expectedValue)
        assertThat(result.variant).isEqualTo(variant)
        assertThat(result.reason).isEqualTo(resolution.reason?.name)
        assertThat(result.errorCode).isNull()
        assertThat(result.errorMessage).isNull()
    }

    @Test
    fun `M give each evaluation its own decision id W getBooleanEvaluation() twice {split features}`(
        @StringForgery flagKey: String,
        @StringForgery fakeFeatureValue: String
    ) {
        // Given
        val resolution =
            ResolutionDetails(value = true, flagMetadata = mapOf("__dd_feature.holdout.key" to fakeFeatureValue))
        whenever(mockFlagsClient.resolve(flagKey, false)).thenReturn(resolution)

        // When
        val first = provider.getBooleanEvaluation(flagKey, false, null)
        val second = provider.getBooleanEvaluation(flagKey, false, null)

        // Then
        val firstId = checkNotNull(first.metadata.getInt("__dd_exposure_decision"))
        val secondId = checkNotNull(second.metadata.getInt("__dd_exposure_decision"))
        assertThat(firstId).isNotEqualTo(secondId)
        assertThat(first.metadata.getString("__dd_feature.holdout.key")).isEqualTo(fakeFeatureValue)
    }

    @Test
    fun `M retain invocation decision W getBooleanEvaluation() {no features and no exposure}`(
        @StringForgery flagKey: String,
        @StringForgery fakeAllocationKey: String
    ) {
        // Given
        val resolution = ResolutionDetails(value = true, flagMetadata = mapOf("allocationKey" to fakeAllocationKey))
        whenever(mockFlagsClient.resolve(flagKey, false)).thenReturn(resolution)

        // When
        val result = provider.getBooleanEvaluation(flagKey, false, null)

        // Then
        assertThat(result.metadata.getInt("__dd_exposure_decision")).isNotNull()
    }

    @Test
    fun `M delegate to FlagsClient and convert result W getStringEvaluation()`(
        forge: Forge,
        @StringForgery flagKey: String,
        @StringForgery expectedValue: String,
        @StringForgery defaultValue: String,
        @StringForgery variant: String
    ) {
        // Given
        val resolution = ResolutionDetails(
            value = expectedValue,
            variant = variant,
            reason = forge.aValueFrom(ResolutionReason::class.java)
        )
        whenever(mockFlagsClient.resolve(flagKey, defaultValue)).thenReturn(resolution)

        // When
        val result = provider.getStringEvaluation(flagKey, defaultValue, null)

        // Then
        assertThat(result.value).isEqualTo(expectedValue)
        assertThat(result.variant).isEqualTo(variant)
        assertThat(result.reason).isEqualTo(resolution.reason?.name)
    }

    @Test
    fun `M delegate to FlagsClient and convert result W getIntegerEvaluation()`(
        forge: Forge,
        @StringForgery flagKey: String,
        @StringForgery variant: String
    ) {
        // Given
        val expectedValue = forge.anInt()
        val defaultValue = forge.anInt()
        val resolution = ResolutionDetails(
            value = expectedValue,
            variant = variant,
            reason = forge.aValueFrom(ResolutionReason::class.java)
        )
        whenever(mockFlagsClient.resolve(flagKey, defaultValue)).thenReturn(resolution)

        // When
        val result = provider.getIntegerEvaluation(flagKey, defaultValue, null)

        // Then
        assertThat(result.value).isEqualTo(expectedValue)
        assertThat(result.variant).isEqualTo(variant)
    }

    @Test
    fun `M delegate to FlagsClient and convert result W getDoubleEvaluation()`(
        forge: Forge,
        @StringForgery flagKey: String,
        @StringForgery variant: String
    ) {
        // Given
        val expectedValue = forge.aDouble()
        val defaultValue = forge.aDouble()
        val resolution = ResolutionDetails(
            value = expectedValue,
            variant = variant,
            reason = forge.aValueFrom(ResolutionReason::class.java)
        )
        whenever(mockFlagsClient.resolve(flagKey, defaultValue)).thenReturn(resolution)

        // When
        val result = provider.getDoubleEvaluation(flagKey, defaultValue, null)

        // Then
        assertThat(result.value).isEqualTo(expectedValue)
        assertThat(result.variant).isEqualTo(variant)
    }

    @Test
    fun `M properly convert error details W evaluation with error`(
        forge: Forge,
        @StringForgery flagKey: String,
        @StringForgery errorMessage: String
    ) {
        // Given - test error conversion with any type (using boolean as example)
        val defaultValue = forge.aBool()
        val errorCode = forge.aValueFrom(ErrorCode::class.java)
        val resolution = ResolutionDetails(
            value = defaultValue,
            errorCode = errorCode,
            errorMessage = errorMessage,
            reason = ResolutionReason.ERROR
        )
        whenever(mockFlagsClient.resolve(flagKey, defaultValue)).thenReturn(resolution)

        // When
        val result = provider.getBooleanEvaluation(flagKey, defaultValue, null)

        // Then - verify error details are properly converted
        assertThat(result.value).isEqualTo(defaultValue)
        assertThat(result.variant).isNull()
        assertThat(result.errorCode).isNotNull
        assertThat(result.errorMessage).isEqualTo(errorMessage)
        assertThat(result.reason).isEqualTo("ERROR")
    }

    // endregion

    // region Object Evaluation
    // Note: Object evaluation has unique logic with sentinel values and type conversion,
    // so we need more thorough tests here.

    @Test
    fun `M convert Map to Value structure W getObjectEvaluation() {successful resolution}`(
        forge: Forge,
        @StringForgery flagKey: String,
        @StringForgery variant: String
    ) {
        // Given
        val defaultValue = Value.Structure(
            forge.aMap {
                anAlphabeticalString() to Value.String(anAlphabeticalString())
            }
        )
        val expectedMapValue: Map<String, Any?> = forge.aMap {
            anAlphabeticalString() to anAlphabeticalString()
        }
        val resolution = ResolutionDetails(
            value = expectedMapValue,
            variant = variant,
            reason = forge.aValueFrom(ResolutionReason::class.java)
        )
        whenever(mockFlagsClient.resolve(eq(flagKey), any<Map<String, Any?>>())).thenReturn(resolution)

        // When
        val result = provider.getObjectEvaluation(flagKey, defaultValue, null)

        // Then - verify Map is converted to Value.Structure
        assertThat(result.value).isInstanceOf(Value.Structure::class.java)
        assertThat(result.variant).isEqualTo(variant)
        assertThat(result.reason).isEqualTo(resolution.reason?.name)
        assertThat(result.errorCode).isNull()
        assertThat(result.errorMessage).isNull()
        val structure = checkNotNull(result.value.asStructure())
        assertThat(structure.keys).isEqualTo(expectedMapValue.keys)
        expectedMapValue.forEach { (key, value) ->
            assertThat(structure[key]).isInstanceOf(Value.String::class.java)
            assertThat((structure[key] as Value.String).asString()).isEqualTo(value.toString())
        }
    }

    @Test
    fun `M preserve original default Value W getObjectEvaluation() {sentinel returned}`(
        @StringForgery flagKey: String,
        @Forgery fakeErrorCode: ErrorCode,
        @StringForgery errorMessage: String
    ) {
        // Given - test that when FlagsClient returns the sentinel, we return the original default
        // This is the key logic of getObjectEvaluation: avoiding unnecessary conversions
        val defaultValue = Value.Structure(
            mapOf(
                "intValue" to Value.Integer(42),
                "boolValue" to Value.Boolean(true),
                "doubleValue" to Value.Double(3.14),
                "stringValue" to Value.String("test"),
                "nested" to Value.Structure(mapOf("key" to Value.String("value")))
            )
        )
        val resolution = ResolutionDetails(
            value = emptyMap<String, Any?>(), // Sentinel: empty map returned by FlagsClient
            errorCode = fakeErrorCode,
            errorMessage = errorMessage,
            reason = ResolutionReason.ERROR
        )
        whenever(mockFlagsClient.resolve(eq(flagKey), any<Map<String, Any?>>()))
            .thenReturn(resolution)

        // When
        val result = provider.getObjectEvaluation(flagKey, defaultValue, null)

        // Then - original defaultValue is returned unchanged (preserving types)
        assertThat(result.value).isSameAs(defaultValue)
        assertThat(result.variant).isNull()
        assertThat(result.errorCode).isNotNull()
        assertThat(result.errorMessage).isEqualTo(errorMessage)
        assertThat(result.reason).isEqualTo("ERROR")

        // Verify types are preserved (not converted to strings)
        val structure = checkNotNull(result.value.asStructure())
        assertThat(structure["intValue"]).isInstanceOf(Value.Integer::class.java)
        assertThat((structure["intValue"] as Value.Integer).asInteger()).isEqualTo(42)
        assertThat(structure["boolValue"]).isInstanceOf(Value.Boolean::class.java)
        assertThat((structure["boolValue"] as Value.Boolean).asBoolean()).isTrue()
        assertThat(structure["doubleValue"]).isInstanceOf(Value.Double::class.java)
        assertThat(structure["nested"]).isInstanceOf(Value.Structure::class.java)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M retain resolution context and original default W object evaluation returns sentinel`(
        forge: Forge
    ) = runTest {
        // Given
        val flagKey = forge.anAlphabeticalString()
        val originalDefault = Value.Structure(
            mapOf(forge.anAlphabeticalString() to Value.Integer(forge.anInt()))
        )
        val assignmentContext = EvaluationContext(forge.anAlphabeticalString())
        val hookContext = ImmutableContext(targetingKey = forge.anAlphabeticalString())
        val telemetryClient = mock<DatadogFlagTelemetryClient>()
        whenever(
            telemetryClient.resolveForOpenFeature(
                eq(flagKey),
                any<Map<String, Any?>>()
            )
        ).doAnswer { invocation ->
            DatadogOpenFeatureResolution(
                ResolutionDetails(
                    value = invocation.getArgument(1),
                    reason = ResolutionReason.ERROR,
                    errorCode = ErrorCode.TYPE_MISMATCH
                ),
                assignmentContext
            )
        }
        provider = DatadogFlagsProvider.wrap(mockFlagsClient, mockInternalLogger, telemetryClient)
        OpenFeatureAPI.setProviderAndWait(
            provider,
            hookContext,
            UnconfinedTestDispatcher(testScheduler)
        )

        // When
        val result = OpenFeatureAPI.getClient().getObjectDetails(flagKey, originalDefault)

        // Then
        val contextCaptor = argumentCaptor<EvaluationContext>()
        verify(telemetryClient).processOpenFeatureTelemetry(any(), contextCaptor.capture())
        assertThat(result.value).isSameAs(originalDefault)
        assertThat(result.errorCode).isEqualTo(OpenFeatureErrorCode.TYPE_MISMATCH)
        assertThat(contextCaptor.firstValue).isSameAs(assignmentContext)
    }

    // endregion

    // region Provider Lifecycle
    // Note: These tests focus on the provider's behavior - context conversion and delegation.
    // The FlagsClient's actual async/blocking behavior is tested in its own test suite.

    @Test
    fun `M delegate to FlagsClient W initialize() {with context}`() = runTest {
        // Given
        val context = ImmutableContext(targetingKey = "user-123")

        // When
        provider.initialize(context)

        // Then - verify context is converted and passed to FlagsClient
        val contextCaptor = argumentCaptor<EvaluationContext>()
        verify(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())
        assertThat(contextCaptor.firstValue.targetingKey).isEqualTo("user-123")
    }

    @Test
    fun `M use empty context W initialize() {null context}`() = runTest {
        // When
        provider.initialize(null)

        // Then - verify empty context is passed to FlagsClient
        val contextCaptor = argumentCaptor<EvaluationContext>()
        verify(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())
        assertThat(contextCaptor.firstValue).isEqualTo(EvaluationContext.EMPTY)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M settle with Error status W setProviderAndWait() {initialization times out}`() = runTest {
        // Given
        val timeoutMessage = "Flags initialization timed out after 250ms"
        val stubTimeoutError = mock<FlagsInitializationTimeoutException>()
        whenever(stubTimeoutError.message).thenReturn(timeoutMessage)
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            val callback = invocation.getArgument<EvaluationContextCallback>(1)
            callback.onFailure(stubTimeoutError)
        }

        // When
        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = ImmutableContext(targetingKey = "user-123"),
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        // Then
        val status = OpenFeatureAPI.getStatus()
        assertThat(status).isInstanceOf(OpenFeatureStatus.Error::class.java)
        val error = (status as OpenFeatureStatus.Error).error
        assertThat(error).isInstanceOf(OpenFeatureError.GeneralError::class.java)
        assertThat(error).hasMessage(timeoutMessage)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M keep Stale status W setProviderAndWait() {timeout with matching cached assignments}`() = runTest {
        // Given
        val stubTimeoutError = mock<FlagsInitializationTimeoutException>()
        whenever(mockStateObservable.getCurrentState()).thenReturn(FlagsClientState.Stale)
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            checkNotNull(capturedStateListener).onStateChanged(FlagsClientState.Stale)
            val callback = invocation.getArgument<EvaluationContextCallback>(1)
            callback.onFailure(stubTimeoutError)
        }

        // When
        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = ImmutableContext(targetingKey = "user-123"),
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        testScheduler.runCurrent()

        // Then
        assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Stale)
    }

    @Test
    fun `M delegate to FlagsClient W onContextSet() {provider not globally registered}`() = runTest {
        // Given
        val newContext = ImmutableContext(targetingKey = "user-456")
        assertThat(OpenFeatureAPI.getProvider()).isNotSameAs(provider)

        // When
        provider.onContextSet(null, newContext)

        // Then - verify context is converted and passed to FlagsClient
        val contextCaptor = argumentCaptor<EvaluationContext>()
        verify(mockFlagsClient).setEvaluationContext(contextCaptor.capture(), any())
        assertThat(contextCaptor.firstValue.targetingKey).isEqualTo("user-456")
    }

    @Test
    fun `M register only current context W setEvaluationContextAndWait() {older conversion resumes last}`() = runTest {
        // Given
        val conversionStarted = CountDownLatch(1)
        val releaseConversion = CountDownLatch(1)
        val registrations = CopyOnWriteArrayList<String>()
        whenever(mockDelayedContext.getTargetingKey()).thenReturn("first-subject")
        whenever(mockDelayedContext.asMap()).thenAnswer {
            conversionStarted.countDown()
            check(releaseConversion.await(5, TimeUnit.SECONDS))
            emptyMap<String, Value>()
        }
        val secondContext = ImmutableContext(targetingKey = "second-subject")
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            registrations += invocation.getArgument<EvaluationContext>(0).targetingKey
            invocation.getArgument<EvaluationContextCallback>(1).onSuccess()
        }
        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = ImmutableContext(targetingKey = "initial-subject")
        )
        registrations.clear()

        try {
            // When
            val firstUpdate = launch(Dispatchers.Default) {
                OpenFeatureAPI.setEvaluationContextAndWait(mockDelayedContext)
            }
            assertThat(conversionStarted.await(5, TimeUnit.SECONDS)).isTrue()
            val secondUpdate = launch(Dispatchers.Default) {
                OpenFeatureAPI.setEvaluationContextAndWait(secondContext)
            }
            secondUpdate.join()
            releaseConversion.countDown()
            firstUpdate.join()

            // Then
            assertThat(OpenFeatureAPI.getEvaluationContext()).isSameAs(secondContext)
            assertThat(registrations).containsExactly("second-subject")
        } finally {
            releaseConversion.countDown()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @ParameterizedTest
    @EnumSource(ContextUpdateApi::class)
    fun `M return default W public context update {authorized conversion pending}`(
        contextUpdateApi: ContextUpdateApi
    ) = runTest {
        // Given
        val flagKey = "flag"
        val defaultValue = false
        val conversionStarted = CountDownLatch(1)
        val releaseConversion = CountDownLatch(1)
        val registrationCompleted = CountDownLatch(1)
        whenever(mockDelayedContext.getTargetingKey()).thenReturn("second-subject")
        whenever(mockDelayedContext.asMap()).thenAnswer {
            conversionStarted.countDown()
            check(releaseConversion.await(5, TimeUnit.SECONDS))
            mapOf(
                "dd_assignment_token" to Value.String("header.payload.signature"),
                "dd_evaluation_telemetry_opt_out" to Value.Boolean(true)
            )
        }
        whenever(mockFlagsClient.resolve(flagKey, defaultValue)).thenReturn(
            ResolutionDetails(value = true, reason = ResolutionReason.TARGETING_MATCH)
        )
        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = ImmutableContext(targetingKey = "first-subject"),
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        testScheduler.runCurrent()
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            invocation.getArgument<EvaluationContextCallback>(1).onSuccess()
            registrationCompleted.countDown()
        }
        val executor = Executors.newFixedThreadPool(2)
        val dispatcher = executor.asCoroutineDispatcher()

        try {
            // When
            val waitUpdate = when (contextUpdateApi) {
                ContextUpdateApi.ASYNC -> {
                    OpenFeatureAPI.setEvaluationContext(mockDelayedContext, dispatcher)
                    null
                }
                ContextUpdateApi.WAIT -> launch(dispatcher) {
                    OpenFeatureAPI.setEvaluationContextAndWait(mockDelayedContext)
                }
            }
            assertThat(conversionStarted.await(5, TimeUnit.SECONDS)).isTrue()

            // Then
            assertThat(OpenFeatureAPI.getEvaluationContext()).isSameAs(mockDelayedContext)
            assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Reconciling)

            // When
            val pendingDetails = OpenFeatureAPI.getClient().getBooleanDetails(flagKey, defaultValue)

            // Then
            assertThat(pendingDetails.value).isEqualTo(defaultValue)
            assertThat(pendingDetails.reason).isEqualTo(ResolutionReason.ERROR.name)
            assertThat(pendingDetails.errorCode).isEqualTo(OpenFeatureErrorCode.PROVIDER_NOT_READY)
            assertThat(
                pendingDetails.toDatadogFlagEvaluationDetails(fallbackTimestampMs = 0).telemetryPolicy.evaluations
            ).isEqualTo(TelemetryDetailLevel.NONE)
            assertThat(
                pendingDetails.toDatadogFlagEvaluationDetails(fallbackTimestampMs = 0).telemetryPolicy.exposures
            ).isEqualTo(TelemetryDetailLevel.NONE)
            assertThat(
                pendingDetails.toDatadogFlagEvaluationDetails(fallbackTimestampMs = 0).evaluatedAtMs
            ).isEqualTo(PROVIDER_EVALUATED_AT_MS)
            verify(mockFlagsClient, never()).resolve(flagKey, defaultValue)

            // When
            checkNotNull(capturedStateListener).onStateChanged(FlagsClientState.Ready)
            testScheduler.runCurrent()

            // Then
            assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Reconciling)

            // When
            releaseConversion.countDown()
            assertThat(registrationCompleted.await(5, TimeUnit.SECONDS)).isTrue()
            waitUpdate?.join()
            dispatcher.close()
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue()
            val admittedDetails = OpenFeatureAPI.getClient().getBooleanDetails(flagKey, defaultValue)

            // Then
            assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Ready)
            assertThat(admittedDetails.value).isTrue()
            verify(mockFlagsClient).resolve(flagKey, defaultValue)
        } finally {
            releaseConversion.countDown()
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M keep equivalent admitted context ready W equal context instance replaces global context`() = runTest {
        // Given
        val flagKey = "flag"
        val defaultValue = false
        val attributes = mapOf("plan" to Value.String("pro"))
        val admittedContext = ImmutableContext(targetingKey = "subject", attributes = attributes)
        val equalReplacement = ImmutableContext(targetingKey = "subject", attributes = attributes)
        whenever(mockFlagsClient.resolve(flagKey, defaultValue)).thenReturn(
            ResolutionDetails(value = true, reason = ResolutionReason.TARGETING_MATCH)
        )
        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = admittedContext,
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        testScheduler.runCurrent()

        // When
        OpenFeatureAPI.setEvaluationContextAndWait(equalReplacement)
        val details = OpenFeatureAPI.getClient().getBooleanDetails(flagKey, defaultValue)

        // Then
        assertThat(OpenFeatureAPI.getEvaluationContext()).isSameAs(equalReplacement)
        assertThat(details.value).isTrue()
        assertThat(details.errorCode).isNull()
        verify(mockFlagsClient).resolve(flagKey, defaultValue)
    }

    @Test
    fun `M admit context W equal context instance replaces global during conversion`() = runTest {
        // Given
        val flagKey = "flag"
        val defaultValue = false
        val conversionStarted = CountDownLatch(1)
        val releaseConversion = CountDownLatch(1)
        val attributes = mapOf("plan" to Value.String("pro"))
        val updatingContext = TestEvaluationContext(
            delegate = ImmutableContext(targetingKey = "subject", attributes = attributes),
            conversionStarted = conversionStarted,
            releaseConversion = releaseConversion
        )
        val equalReplacement = TestEvaluationContext(
            delegate = ImmutableContext(targetingKey = "subject", attributes = attributes)
        )
        whenever(mockFlagsClient.resolve(flagKey, defaultValue)).thenReturn(
            ResolutionDetails(value = true, reason = ResolutionReason.TARGETING_MATCH)
        )
        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = ImmutableContext(targetingKey = "initial-subject")
        )
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()

        try {
            val updating = launch(dispatcher) {
                OpenFeatureAPI.setEvaluationContextAndWait(updatingContext)
            }
            assertThat(conversionStarted.await(5, TimeUnit.SECONDS)).isTrue()

            // When
            OpenFeatureAPI.setEvaluationContextAndWait(equalReplacement)
            releaseConversion.countDown()
            updating.join()
            val details = OpenFeatureAPI.getClient().getBooleanDetails(flagKey, defaultValue)

            // Then
            assertThat(OpenFeatureAPI.getEvaluationContext()).isSameAs(equalReplacement)
            assertThat(details.value).isTrue()
            assertThat(details.errorCode).isNull()
            verify(mockFlagsClient).resolve(flagKey, defaultValue)
        } finally {
            releaseConversion.countDown()
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `M register only current context W setEvaluationContext() {older conversion resumes last}`() = runTest {
        // Given
        val conversionStarted = CountDownLatch(1)
        val releaseConversion = CountDownLatch(1)
        val secondRegistered = CountDownLatch(1)
        val registrations = CopyOnWriteArrayList<String>()
        whenever(mockDelayedContext.getTargetingKey()).thenReturn("first-subject")
        whenever(mockDelayedContext.asMap()).thenAnswer {
            conversionStarted.countDown()
            check(releaseConversion.await(5, TimeUnit.SECONDS))
            emptyMap<String, Value>()
        }
        val secondContext = ImmutableContext(targetingKey = "second-subject")
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            val targetingKey = invocation.getArgument<EvaluationContext>(0).targetingKey
            registrations += targetingKey
            invocation.getArgument<EvaluationContextCallback>(1).onSuccess()
            if (targetingKey == "second-subject") secondRegistered.countDown()
        }
        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = ImmutableContext(targetingKey = "initial-subject")
        )
        registrations.clear()
        val executor = Executors.newFixedThreadPool(2)
        val dispatcher = executor.asCoroutineDispatcher()

        try {
            // When
            OpenFeatureAPI.setEvaluationContext(mockDelayedContext, dispatcher)
            assertThat(conversionStarted.await(5, TimeUnit.SECONDS)).isTrue()
            OpenFeatureAPI.setEvaluationContext(secondContext, dispatcher)
            assertThat(secondRegistered.await(5, TimeUnit.SECONDS)).isTrue()
            releaseConversion.countDown()
            dispatcher.close()
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue()

            // Then
            assertThat(OpenFeatureAPI.getEvaluationContext()).isSameAs(secondContext)
            assertThat(registrations).containsExactly("second-subject")
        } finally {
            releaseConversion.countDown()
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @ParameterizedTest
    @EnumSource(ContextUpdateApi::class)
    fun `M keep Stale status W public context update {older completion follows newer stale}`(
        contextUpdateApi: ContextUpdateApi
    ) = runTest {
        // Given
        val firstTargetingKey = "first-subject"
        val secondTargetingKey = "second-subject"
        val firstContext = ImmutableContext(targetingKey = firstTargetingKey)
        val secondContext = ImmutableContext(targetingKey = secondTargetingKey)
        val callbacks = mutableMapOf<String, EvaluationContextCallback>()
        var currentState: FlagsClientState = FlagsClientState.Ready
        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = ImmutableContext(targetingKey = "initial-subject"),
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )
        whenever(mockStateObservable.getCurrentState()).thenAnswer { currentState }
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            val context = invocation.getArgument<EvaluationContext>(0)
            callbacks[context.targetingKey] = invocation.getArgument(1)
        }

        fun startUpdate(context: ImmutableContext) {
            when (contextUpdateApi) {
                ContextUpdateApi.ASYNC -> OpenFeatureAPI.setEvaluationContext(
                    context,
                    UnconfinedTestDispatcher(testScheduler)
                )
                ContextUpdateApi.WAIT -> launch { OpenFeatureAPI.setEvaluationContextAndWait(context) }
            }
        }

        startUpdate(firstContext)
        testScheduler.runCurrent()
        startUpdate(secondContext)
        testScheduler.runCurrent()

        // When
        currentState = FlagsClientState.Stale
        checkNotNull(capturedStateListener).onStateChanged(FlagsClientState.Stale)
        testScheduler.runCurrent()
        assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Stale)

        currentState = FlagsClientState.Ready
        checkNotNull(callbacks[firstTargetingKey]).onSuccess()
        testScheduler.runCurrent()
        currentState = FlagsClientState.Stale
        checkNotNull(callbacks[secondTargetingKey]).onFailure(RuntimeException("refresh failed"))
        testScheduler.runCurrent()

        // Then
        assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Stale)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M keep Ready status W setProviderAndWait() {timeout callback follows recovery}`() = runTest {
        // Given
        val context = ImmutableContext(targetingKey = "subject")
        val timeout = mock<FlagsInitializationTimeoutException>()
        lateinit var callback: EvaluationContextCallback
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            callback = invocation.getArgument(1)
        }
        val initialization = launch {
            OpenFeatureAPI.setProviderAndWait(
                provider = provider,
                initialContext = context,
                dispatcher = UnconfinedTestDispatcher(testScheduler)
            )
        }
        testScheduler.runCurrent()

        // When
        checkNotNull(capturedStateListener).onStateChanged(FlagsClientState.Ready)
        testScheduler.runCurrent()
        whenever(mockStateObservable.getCurrentState()).thenReturn(
            FlagsClientState.Error(timeout),
            FlagsClientState.Ready
        )
        callback.onFailure(timeout)
        testScheduler.runCurrent()

        // Then
        assertThat(initialization.isCompleted).isTrue()
        assertThat(initialization.isCancelled).isFalse()
        assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Ready)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `M keep Stale status W setEvaluationContextAndWait() {failed refresh with same-subject fallback}`() = runTest {
        // Given
        var currentState: FlagsClientState = FlagsClientState.Ready
        var updateCount = 0
        whenever(mockStateObservable.getCurrentState()).thenAnswer { currentState }
        whenever(mockFlagsClient.setEvaluationContext(any(), any())).doAnswer { invocation ->
            updateCount++
            currentState = if (updateCount == 1) FlagsClientState.Ready else FlagsClientState.Stale
            checkNotNull(capturedStateListener).onStateChanged(currentState)
            val callback = invocation.getArgument<EvaluationContextCallback>(1)
            if (currentState == FlagsClientState.Ready) {
                callback.onSuccess()
            } else {
                callback.onFailure(RuntimeException("Unable to fetch feature flags"))
            }
        }
        val initialContext = ImmutableContext(
            targetingKey = "subject",
            attributes = mapOf("dd_assignment_token" to Value.String("header.payload.signature"))
        )
        val refreshedContext = ImmutableContext(
            targetingKey = "subject",
            attributes = mapOf(
                "dd_assignment_token" to Value.String("header.payload.signature"),
                "plan" to Value.String("requested")
            )
        )

        OpenFeatureAPI.setProviderAndWait(
            provider = provider,
            initialContext = initialContext,
            dispatcher = UnconfinedTestDispatcher(testScheduler)
        )

        // When
        OpenFeatureAPI.setEvaluationContextAndWait(refreshedContext)
        testScheduler.runCurrent()

        // Then
        assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Stale)
    }

    // endregion

    enum class ContextUpdateApi {
        ASYNC,
        WAIT
    }

    private class TestEvaluationContext(
        private val delegate: ImmutableContext,
        private val conversionStarted: CountDownLatch? = null,
        private val releaseConversion: CountDownLatch? = null
    ) : OpenFeatureEvaluationContext by delegate {
        override fun asMap(): Map<String, Value> {
            conversionStarted?.countDown()
            releaseConversion?.let { check(it.await(5, TimeUnit.SECONDS)) }
            return delegate.asMap()
        }

        override fun equals(other: Any?): Boolean =
            other is TestEvaluationContext && delegate == other.delegate

        override fun hashCode(): Int = delegate.hashCode()
    }

    // region Provider Events
    // Note: These tests verify the provider correctly converts FlagsClient state changes
    // to OpenFeature events and properly manages listener lifecycle.

    @Test
    fun `M register listener W observe() {flow collected}`() = runTest {
        // When
        val job = launch {
            provider.observe().collect { }
        }
        // Wait for the listener to be registered by running pending coroutines
        testScheduler.runCurrent()

        // Then - listener is registered (verified by captured listener)
        assertThat(capturedStateListener).isNotNull()
        verify(mockStateObservable).addListener(any())

        job.cancel()
    }

    @Test
    fun `M emit ProviderReady event W observe() {state changes to Ready}`() = runTest {
        // Given
        val events = mutableListOf<OpenFeatureProviderEvents>()

        // When
        val job = launch {
            provider.observe().collect { events.add(it) }
        }
        testScheduler.runCurrent() // Start the flow collection
        checkNotNull(capturedStateListener).onStateChanged(FlagsClientState.Ready)
        testScheduler.runCurrent() // Process the state change
        job.cancel()

        // Then - Ready state is converted to ProviderReady event
        assertThat(events).hasSize(1)
        assertThat(events[0]).isInstanceOf(OpenFeatureProviderEvents.ProviderReady::class.java)
    }

    @Test
    fun `M emit recoverable ProviderError then ProviderReady W observe() {timeout recovers}`() = runTest {
        // Given
        val events = mutableListOf<OpenFeatureProviderEvents>()
        val timeoutMessage = "Flags initialization timed out after 250ms"
        val stubTimeoutError = mock<FlagsInitializationTimeoutException>()
        whenever(stubTimeoutError.message).thenReturn(timeoutMessage)
        val errorState = FlagsClientState.Error(stubTimeoutError)

        // When
        val job = launch {
            provider.observe().collect { events.add(it) }
        }
        testScheduler.runCurrent()
        checkNotNull(capturedStateListener).onStateChanged(errorState)
        checkNotNull(capturedStateListener).onStateChanged(FlagsClientState.Ready)
        testScheduler.runCurrent()
        job.cancel()

        // Then - the timeout is recoverable and a late result restores readiness
        assertThat(events).hasSize(2)
        val providerError = events[0] as OpenFeatureProviderEvents.ProviderError
        assertThat(providerError.error).isInstanceOf(OpenFeatureError.GeneralError::class.java)
        assertThat(providerError.error).hasMessage(timeoutMessage)
        assertThat(events[1]).isInstanceOf(OpenFeatureProviderEvents.ProviderReady::class.java)
    }

    @Test
    fun `M filter NotReady state W observe() {state changes to NotReady}`() = runTest {
        // Given
        val events = mutableListOf<OpenFeatureProviderEvents>()

        // When
        val job = launch {
            provider.observe().collect { events.add(it) }
        }
        testScheduler.runCurrent()
        checkNotNull(capturedStateListener).onStateChanged(FlagsClientState.NotReady)
        testScheduler.runCurrent()
        job.cancel()

        // Then - NotReady is filtered (handled by blocking initialize())
        assertThat(events).isEmpty()
    }

    @Test
    fun `M filter Reconciling state W observe() {state changes to Reconciling}`() = runTest {
        // Given
        val events = mutableListOf<OpenFeatureProviderEvents>()

        // When
        val job = launch {
            provider.observe().collect { events.add(it) }
        }
        testScheduler.runCurrent()
        checkNotNull(capturedStateListener).onStateChanged(FlagsClientState.Reconciling)
        testScheduler.runCurrent()
        job.cancel()

        // Then - Reconciling is filtered (SDK emits PROVIDER_RECONCILING)
        assertThat(events).isEmpty()
    }

    @Test
    fun `M unregister listener W observe() {flow cancelled}`() = runTest {
        // When
        val job = launch {
            provider.observe().collect { }
        }
        testScheduler.runCurrent()
        assertThat(capturedStateListener).isNotNull()
        verify(mockStateObservable).addListener(any())

        job.cancel()
        testScheduler.runCurrent() // Process cancellation

        // Then - listener is cleaned up
        verify(mockStateObservable).removeListener(any())
    }

    // endregion

    // region Shutdown

    @Test
    fun `M not throw exception W shutdown()`() {
        assertDoesNotThrow { provider.shutdown() }
    }

    // endregion
}
