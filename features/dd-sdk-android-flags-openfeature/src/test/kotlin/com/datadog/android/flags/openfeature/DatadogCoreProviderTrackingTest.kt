/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags._FlagsTrackingInternalProxy
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.flags.openfeature.CoreProviderFixtures.DEPENDENT_RULES_WIRE
import com.datadog.android.flags.openfeature.CoreProviderFixtures.PRECOMPUTED_WIRE
import com.datadog.android.flags.openfeature.CoreProviderFixtures.RULES_WIRE
import com.datadog.android.flags.openfeature.CoreProviderFixtures.STATIC_FLAG
import com.datadog.android.flags.openfeature.CoreProviderFixtures.TEST_FLAG
import com.datadog.android.flags.openfeature.CoreProviderFixtures.canadaSubject
import com.datadog.android.flags.openfeature.CoreProviderFixtures.context
import com.datadog.android.flags.openfeature.CoreProviderFixtures.openFeatureErrorOf
import com.datadog.android.flags.openfeature.CoreProviderFixtures.precomputedEntry
import com.datadog.android.flags.openfeature.CoreProviderFixtures.rulesWire
import com.datadog.android.flags.openfeature.CoreProviderFixtures.staticUser
import com.datadog.android.flags.openfeature.CoreProviderFixtures.usSubject
import com.datadog.android.flags.openfeature.CoreProviderFixtures.wire
import com.datadog.android.internal.time.TimeProvider
import com.datadog.tools.unit.forge.BaseConfigurator
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.Hook
import dev.openfeature.kotlin.sdk.HookContext
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.Value
import dev.openfeature.kotlin.sdk.exceptions.ErrorCode
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.invocation.InvocationOnMock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.isNull
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import dev.openfeature.kotlin.sdk.EvaluationContext as OpenFeatureEvaluationContext

/**
 * The browser SDK's tracking tests of `DatadogCoreProvider` that apply to Android (`core-provider-exposure-cache.spec
 * .ts`, `core-tracking.spec.ts` and the evaluation telemetry opt-out cases), ported with the cases of the iOS port.
 *
 * The tracking proxy is a fake with the repeat rule of the browser's exposure cache: an exposure is new when its flag,
 * subject, allocation, variant, split serial ID or configuration ID changes.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalFlagsApi::class)
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(BaseConfigurator::class)
internal class DatadogCoreProviderTrackingTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockTracking: _FlagsTrackingInternalProxy

    @LongForgery(min = 0L)
    var fakeNowMs: Long = 0L

    private val recordedExposures = mutableSetOf<String>()
    private val sentExposures = mutableListOf<String>()
    private val exposureEvaluations = mutableListOf<ExposureEvaluation>()

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeNowMs
        whenever(mockTracking.isExposureRecorded(any(), any(), any(), anyOrNull())) doAnswer { invocation ->
            exposureEntry(invocation)?.let { it in recordedExposures }
        }
        whenever(mockTracking.recordExposure(any(), any(), any(), anyOrNull(), any())) doAnswer { invocation ->
            exposureEntry(invocation)?.let { entry ->
                val isNew = recordedExposures.add(entry)
                if (isNew) sentExposures += entry
                !isNew
            }
        }
    }

    @AfterEach
    fun `tear down`() = runTest {
        OpenFeatureAPI.shutdown()
    }

    // region Exposures

    @Test
    fun `M stamp the verdict and track the evaluation W getBooleanEvaluation() {rules, exposure}`() = runTest {
        // The iOS port: "tracks rules-based evaluations with the supplied context"
        val provider = provider(RULES_WIRE)
        provider.initialize(usSubject())

        // When
        val result = provider.getBooleanEvaluation(TEST_FLAG, false, usSubject())

        // Then
        val trackedContext = EvaluationContext("user-1", mapOf("country" to "US"))
        val configurationId = checkNotNull(result.metadata.getString("__dd_core_configuration_id"))
        assertThat(result.metadata.getBoolean("__dd_exposure_cache_hit")).isFalse()
        argumentCaptor<UnparsedFlag> {
            verify(mockTracking).isExposureRecorded(eq(TEST_FLAG), capture(), eq(trackedContext), eq(configurationId))
            assertThat(firstValue.allocationKey).isEqualTo("allocation")
            assertThat(firstValue.variationKey).isEqualTo("on")
            assertThat(firstValue.doLog).isTrue()
        }
        verify(mockTracking).trackEvaluationEvent(
            eq(TEST_FLAG),
            any(),
            eq(trackedContext),
            isNull(),
            eq(false),
            eq(fakeNowMs)
        )
        verify(mockTracking).trackRumEvaluation(TEST_FLAG, "on")
        // Only the provider hook records the exposure.
        verify(mockTracking, never()).recordExposure(any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M record one exposure and stamp its verdict W getBooleanDetails() twice`() = runTest {
        // "stamps one verdict per evaluation and agrees with the Datadog send"
        start(provider(RULES_WIRE), usSubject())

        // When
        val first = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)
        val second = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)

        // Then
        assertThat(first.value).isTrue()
        assertThat(first.variant).isEqualTo("on")
        assertThat(first.metadata.getBoolean("__dd_exposure_cache_hit")).isFalse()
        assertThat(second.metadata.getBoolean("__dd_exposure_cache_hit")).isTrue()
        verify(mockTracking, times(2)).recordExposure(eq(TEST_FLAG), any(), any(), anyOrNull(), eq(fakeNowMs))
        assertThat(sentExposures).hasSize(1)
        assertThat(exposureEvaluations.map { it.shouldSend() }).containsExactly(true, false)
        assertThat(exposureEvaluations.map { it.isCacheHit }).containsExactly(false, true)
        assertThat(exposureEvaluations.first().allocationKey).isEqualTo("allocation")
        assertThat(exposureEvaluations.first().targetingKey).isEqualTo("user-1")
    }

    @Test
    fun `M neither stamp nor record W getBooleanDetails() {missing flag}`() = runTest {
        // "does not stamp or record a failed evaluation"
        start(provider(RULES_WIRE), usSubject())

        // When
        val failed = OpenFeatureAPI.getClient().getBooleanDetails("missing-flag", false)
        val served = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)

        // Then
        assertThat(failed.errorCode).isEqualTo(ErrorCode.FLAG_NOT_FOUND)
        assertThat(failed.metadata.getBoolean("__dd_exposure_cache_hit")).isNull()
        assertThat(served.metadata.getBoolean("__dd_exposure_cache_hit")).isFalse()
        assertThat(sentExposures).hasSize(1)
        // A failed evaluation still has an evaluation event, with its error code, and no RUM evaluation.
        verify(mockTracking).trackEvaluationEvent(
            eq("missing-flag"),
            isNull(),
            any(),
            eq("FLAG_NOT_FOUND"),
            eq(false),
            eq(fakeNowMs)
        )
        verify(mockTracking, never()).trackRumEvaluation(eq("missing-flag"), any())
        assertThat(exposureEvaluations.map { it.isExposure }).containsExactly(false, true)
    }

    @Test
    fun `M not stamp a verdict W getBooleanEvaluation() {allocation that does not log exposures}`() = runTest {
        // The iOS port: "does not stamp a verdict for an allocation that does not log exposures"
        val provider = provider(RULES_WIRE)
        provider.initialize(canadaSubject())

        // When
        val result = provider.getBooleanEvaluation(TEST_FLAG, false, canadaSubject())

        // Then
        assertThat(result.metadata.getBoolean("doLog")).isFalse()
        assertThat(result.metadata.getBoolean("__dd_exposure_cache_hit")).isNull()
        assertThat(result.metadata.getString("__dd_core_configuration_id")).isNull()
        verify(mockTracking).trackRumEvaluation(TEST_FLAG, "on")
    }

    @Test
    fun `M leave the assignment token out of tracking W getBooleanEvaluation() {token in the context}`() = runTest {
        // The iOS port: "leaves the assignment token out of tracking"
        val provider = provider(RULES_WIRE)
        val context = context(
            "user-1",
            "country" to Value.String("US"),
            "dd_assignment_token" to Value.String("header.payload.signature")
        )
        provider.initialize(context)

        // When
        provider.getBooleanEvaluation(TEST_FLAG, false, context)

        // Then
        verify(mockTracking).isExposureRecorded(
            eq(TEST_FLAG),
            any(),
            eq(EvaluationContext("user-1", mapOf("country" to "US"))),
            anyOrNull()
        )
    }

    @Test
    fun `M give another configuration ID W setConfiguration() {precomputed createdAt changed}`() = runTest {
        // The iOS port: "emits another exposure when the precomputed configuration timestamp changes"
        val provider = provider(PRECOMPUTED_WIRE)
        start(provider, staticUser())
        val first = OpenFeatureAPI.getClient().getStringDetails(STATIC_FLAG, "default")

        // When
        val changed = wire(precomputed = precomputedEntry(createdAt = "2026-07-07T00:00:00.000Z"))
        provider.setConfiguration(PortableFlagsConfiguration.fromString(changed))
        val second = OpenFeatureAPI.getClient().getStringDetails(STATIC_FLAG, "default")

        // Then
        assertThat(first.metadata.getBoolean("__dd_exposure_cache_hit")).isFalse()
        assertThat(second.metadata.getBoolean("__dd_exposure_cache_hit")).isFalse()
        assertThat(second.metadata.getString("__dd_core_configuration_id"))
            .isNotNull()
            .isNotEqualTo(first.metadata.getString("__dd_core_configuration_id"))
        assertThat(sentExposures).hasSize(2)
    }

    @Test
    fun `M keep the configuration ID W setConfiguration() {only fetchedAt and etag changed}`() = runTest {
        // The iOS port: "keeps exposures deduplicated when only retrieval metadata changes"
        val provider = provider(rulesWire(etag = "first", fetchedAt = 1.0))
        start(provider, usSubject())
        val first = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)

        // When
        provider.setConfiguration(PortableFlagsConfiguration.fromString(rulesWire(etag = "second", fetchedAt = 2.0)))
        val refetched = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)

        // Then
        assertThat(refetched.metadata.getBoolean("__dd_exposure_cache_hit")).isTrue()
        assertThat(refetched.metadata.getString("__dd_core_configuration_id"))
            .isEqualTo(first.metadata.getString("__dd_core_configuration_id"))
        assertThat(checkNotNull(provider.getConfiguration()).toConfigurationString()).contains("\"etag\":\"second\"")
        assertThat(sentExposures).hasSize(1)
    }

    @Test
    fun `M not let a rejected evaluation consume the exposure W getBooleanDetails() {after hook throws}`() =
        runTest {
            // "does not let a rejected evaluation consume admission"
            start(provider(RULES_WIRE), usSubject())
            var afterCalls = 0
            OpenFeatureAPI.addHooks(
                listOf(
                    object : Hook<Any> {
                        override fun after(
                            ctx: HookContext<Any>,
                            details: FlagEvaluationDetails<Any>,
                            hints: Map<String, Any>
                        ) {
                            afterCalls += 1
                            if (afterCalls == 1) error("application hook failed")
                        }
                    }
                )
            )

            // When
            val rejected = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)
            val sentAfterRejection = sentExposures.size
            val retried = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)

            // Then
            assertThat(rejected.errorCode).isEqualTo(ErrorCode.GENERAL)
            assertThat(sentAfterRejection).isZero()
            assertThat(retried.errorCode).isNull()
            assertThat(retried.metadata.getBoolean("__dd_exposure_cache_hit")).isFalse()
            assertThat(sentExposures).hasSize(1)
            assertThat(exposureEvaluations.map { it.shouldSend() }).containsExactly(false, true)
        }

    @Test
    fun `M record the exposure once W getBooleanDetails() {an after hook evaluates the flag again}`() = runTest {
        // "deduplicates a reentrant successful evaluation"
        start(provider(RULES_WIRE), usSubject())
        var nested = false
        OpenFeatureAPI.addHooks(
            listOf(
                object : Hook<Any> {
                    override fun after(
                        ctx: HookContext<Any>,
                        details: FlagEvaluationDetails<Any>,
                        hints: Map<String, Any>
                    ) {
                        if (!nested) {
                            nested = true
                            OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)
                        }
                    }
                }
            )
        )

        // When
        val result = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)

        // Then
        assertThat(result.value).isTrue()
        assertThat(sentExposures).hasSize(1)
        assertThat(exposureEvaluations.map { it.shouldSend() }).containsExactly(true, false)
    }

    @Test
    fun `M record the exposure once W getBooleanDetails() {the exposure callback evaluates the flag again}`() =
        runTest {
            // "deduplicates a nested evaluation from a customer callback"
            start(provider(RULES_WIRE), usSubject())
            OpenFeatureAPI.addHooks(
                listOf(
                    ExposureHook { evaluation ->
                        if (evaluation.isExposure && evaluation.shouldSend()) {
                            OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)
                        }
                    }
                )
            )

            // When
            val result = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)

            // Then
            assertThat(result.value).isTrue()
            assertThat(sentExposures).hasSize(1)
        }

    @Test
    fun `M wait for the exposure cache W initialize()`() = runTest {
        // "waits for the shared cache to load before initialize completes"
        val provider = provider(RULES_WIRE)
        val loading = CountDownLatch(1)
        val loaded = CountDownLatch(1)
        whenever(mockTracking.waitForExposureCache(any())) doAnswer {
            loading.countDown()
            loaded.await(LATCH_TIMEOUT_S, TimeUnit.SECONDS)
        }

        // When
        val initialization = launch(Dispatchers.Default) { provider.initialize(usSubject()) }
        val isLoading = loading.await(LATCH_TIMEOUT_S, TimeUnit.SECONDS)
        val completedBeforeLoad = initialization.isCompleted
        loaded.countDown()
        initialization.join()

        // Then
        assertThat(isLoading).isTrue()
        assertThat(completedBeforeLoad).isFalse()
        verify(mockTracking).waitForExposureCache(5_000L)
    }

    @Test
    fun `M not wait for the exposure cache W initialize() {configuration cannot serve the context}`() = runTest {
        // Given
        val provider = provider()

        // When
        val error = openFeatureErrorOf { provider.initialize(usSubject()) }

        // Then
        assertThat(error).isNotNull()
        verify(mockTracking, never()).waitForExposureCache(any())
    }

    // endregion

    // region Prerequisite flags

    @Test
    fun `M send the prerequisite's events first W getBooleanEvaluation() {flag with a prerequisite}`() = runTest {
        // Like the browser: the evaluation event and the RUM evaluation of each prerequisite come before the flag's.
        val provider = provider(DEPENDENT_RULES_WIRE)
        provider.initialize(usSubject())

        // When
        val result = provider.getBooleanEvaluation(GATE, false, usSubject())

        // Then
        assertThat(result.value).isTrue()
        val trackedContext = EvaluationContext("user-1", mapOf("country" to "US"))
        inOrder(mockTracking) {
            verify(mockTracking)
                .trackEvaluationEvent(eq(LEAF), any(), eq(trackedContext), isNull(), eq(false), eq(fakeNowMs))
            verify(mockTracking)
                .trackEvaluationEvent(eq(GATE), any(), eq(trackedContext), isNull(), eq(false), eq(fakeNowMs))
            verify(mockTracking).trackRumEvaluation(LEAF, "on")
            verify(mockTracking).trackRumEvaluation(GATE, "on")
        }
    }

    @Test
    fun `M record the prerequisite's exposure first W getBooleanDetails() {flag with a prerequisite}`() = runTest {
        // Like the browser: the exposure of the selected prerequisite is recorded, and passed to the ExposureHook,
        // before the flag's.
        start(provider(DEPENDENT_RULES_WIRE), usSubject())

        // When
        val details = OpenFeatureAPI.getClient().getBooleanDetails(GATE, false)

        // Then
        assertThat(details.value).isTrue()
        assertThat(sentExposures.map { it.substringBefore('|') }).containsExactly(LEAF, GATE)
        assertThat(exposureEvaluations.map { it.flagKey }).containsExactly(LEAF, GATE)
        assertThat(exposureEvaluations.map { it.allocationKey }).containsExactly("leaf-allocation", "gate-allocation")
        assertThat(exposureEvaluations.map { it.shouldSend() }).containsExactly(true, true)
    }

    @Test
    fun `M record the prerequisite's exposure W getBooleanDetails() {flag that does not log exposures}`() = runTest {
        // The flag's allocation does not log exposures, but the prerequisite's does. Its exposure still has the
        // configuration ID.
        start(provider(DEPENDENT_RULES_WIRE), usSubject())

        // When
        OpenFeatureAPI.getClient().getBooleanDetails(QUIET_GATE, false)

        // Then
        val entry = sentExposures.single().split('|')
        assertThat(entry.first()).isEqualTo(LEAF)
        assertThat(entry.last()).isNotEqualTo("null")
        assertThat(exposureEvaluations.map { it.flagKey }).containsExactly(LEAF, QUIET_GATE)
        assertThat(exposureEvaluations.map { it.isExposure }).containsExactly(true, false)
    }

    @Test
    fun `M send the failed prerequisite's evaluation event W getBooleanEvaluation() {missing prerequisite}`() =
        runTest {
            // Like the browser: a failed prerequisite has its evaluation event, and the flag exposes nothing.
            val provider = provider(DEPENDENT_RULES_WIRE)
            provider.initialize(usSubject())

            // When
            val result = provider.getBooleanEvaluation(BROKEN_GATE, false, usSubject())

            // Then
            assertThat(result.errorCode).isEqualTo(ErrorCode.GENERAL)
            inOrder(mockTracking) {
                verify(mockTracking).trackEvaluationEvent(
                    eq("missing-flag"),
                    isNull(),
                    any(),
                    eq("FLAG_NOT_FOUND"),
                    eq(false),
                    eq(fakeNowMs)
                )
                verify(mockTracking)
                    .trackEvaluationEvent(eq(BROKEN_GATE), isNull(), any(), eq("GENERAL"), eq(false), eq(fakeNowMs))
            }
            verify(mockTracking, never()).trackRumEvaluation(any(), any())
            verify(mockTracking, never()).isExposureRecorded(any(), any(), any(), anyOrNull())
        }

    @Test
    fun `M send no prerequisite event W getBooleanEvaluation() {subject opted out of telemetry}`() = runTest {
        // Given
        val optedOut = optedOutSubject(Value.Boolean(true))
        val provider = provider(DEPENDENT_RULES_WIRE, telemetryOptOut = true)
        provider.initialize(optedOut)

        // When
        provider.getBooleanEvaluation(GATE, false, optedOut)

        // Then
        verify(mockTracking, never()).trackEvaluationEvent(any(), anyOrNull(), any(), anyOrNull(), any(), any())
        verify(mockTracking, never()).trackRumEvaluation(any(), any())
    }

    @Test
    fun `M report the exact reason W getBooleanEvaluation() {split without a known reason}`() = runTest {
        // Like the browser, the reason is UNKNOWN, which the SDK's ResolutionReason has no case for.
        val provider = provider(DEPENDENT_RULES_WIRE)
        provider.initialize(usSubject())

        // When
        val result = provider.getBooleanEvaluation(UNKNOWN_REASON, false, usSubject())

        // Then
        assertThat(result.value).isTrue()
        assertThat(result.reason).isEqualTo("UNKNOWN")
    }

    // endregion

    // region Evaluation telemetry opt-out

    @Test
    fun `M send only the exposure W getBooleanDetails() {opted-out subject}`() = runTest {
        // The iOS port: "sends only the exposure for an opted-out subject"
        val optedOut = optedOutSubject(Value.Boolean(true))
        start(provider(RULES_WIRE, telemetryOptOut = true), optedOut)

        // When
        val result = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)

        // Then
        assertThat(result.value).isTrue()
        assertThat(result.metadata.getBoolean("__dd_exposure_cache_hit")).isFalse()
        assertThat(sentExposures).hasSize(1)
        verify(mockTracking, never()).trackEvaluationEvent(any(), anyOrNull(), any(), anyOrNull(), any(), any())
        verify(mockTracking, never()).trackRumEvaluation(any(), any())
    }

    @Test
    fun `M track every subject W getBooleanEvaluation() {opt-out parameter not enabled}`() = runTest {
        // The iOS port: "tracks every subject when the opt-out parameter is not enabled"
        val optedOut = optedOutSubject(Value.Boolean(true))
        val provider = provider(RULES_WIRE)
        provider.initialize(optedOut)

        // When
        provider.getBooleanEvaluation(TEST_FLAG, false, optedOut)

        // Then
        verify(mockTracking).trackEvaluationEvent(eq(TEST_FLAG), any(), any(), isNull(), eq(false), eq(fakeNowMs))
        verify(mockTracking).trackRumEvaluation(TEST_FLAG, "on")
    }

    @Test
    fun `M track the subject W getBooleanEvaluation() {opt-out value that is not boolean true}`(forge: Forge) =
        runTest {
            // The iOS port: "opts out only with boolean true"
            val context = optedOutSubject(
                forge.anElementFrom(Value.String("true"), Value.Integer(1), Value.Boolean(false), Value.Null)
            )
            val provider = provider(RULES_WIRE, telemetryOptOut = true)
            provider.initialize(context)

            // When
            provider.getBooleanEvaluation(TEST_FLAG, false, context)

            // Then
            verify(mockTracking).trackEvaluationEvent(eq(TEST_FLAG), any(), any(), isNull(), eq(false), eq(fakeNowMs))
            verify(mockTracking).trackRumEvaluation(TEST_FLAG, "on")
        }

    @Test
    fun `M suppress telemetry W getBooleanEvaluation() {last context set opted out}`() = runTest {
        // The iOS port: "keeps telemetry suppressed while the last context set opted out"
        val provider = provider(RULES_WIRE, telemetryOptOut = true)
        provider.initialize(optedOutSubject(Value.Boolean(true)))

        // When
        provider.getBooleanEvaluation(TEST_FLAG, false, usSubject())

        // Then
        verify(mockTracking, never()).trackEvaluationEvent(any(), anyOrNull(), any(), anyOrNull(), any(), any())
        verify(mockTracking, never()).trackRumEvaluation(any(), any())
    }

    @Test
    fun `M track again W getBooleanEvaluation() {context without opt-out set after an opted-out one}`() = runTest {
        // The iOS port: "keeps telemetry suppressed while the last context set opted out"
        val optedOut = optedOutSubject(Value.Boolean(true))
        val provider = provider(RULES_WIRE, telemetryOptOut = true)
        provider.initialize(optedOut)
        provider.onContextSet(optedOut, usSubject())

        // When
        provider.getBooleanEvaluation(TEST_FLAG, false, usSubject())

        // Then
        verify(mockTracking).trackEvaluationEvent(eq(TEST_FLAG), any(), any(), isNull(), eq(false), eq(fakeNowMs))
        verify(mockTracking).trackRumEvaluation(TEST_FLAG, "on")
    }

    // endregion

    // region Per-provider recording options

    @Test
    fun `M track the evaluation without an exposure W getBooleanDetails() {recordExposures off}`() = runTest {
        // The browser: "nothing is sent to the exposure intake, the exposure cache is neither read nor written, and
        // ExposureHook reports isExposure() false". The prerequisite is not an exposure either.
        start(provider(DEPENDENT_RULES_WIRE, recordExposures = false), usSubject())

        // When
        val details = OpenFeatureAPI.getClient().getBooleanDetails(GATE, false)

        // Then
        assertThat(details.value).isTrue()
        assertThat(details.metadata.getBoolean("__dd_exposure_cache_hit")).isNull()
        assertThat(sentExposures).isEmpty()
        assertThat(exposureEvaluations.map { it.flagKey }).containsExactly(LEAF, GATE)
        assertThat(exposureEvaluations.map { it.isExposure }).containsExactly(false, false)
        verify(mockTracking, never()).waitForExposureCache(any())
        verify(mockTracking, never()).isExposureRecorded(any(), any(), any(), anyOrNull())
        verify(mockTracking, never()).recordExposure(any(), any(), any(), anyOrNull(), any())
        verify(mockTracking).trackEvaluationEvent(eq(GATE), any(), any(), isNull(), eq(false), eq(fakeNowMs))
        verify(mockTracking).trackRumEvaluation(GATE, "on")
    }

    @Test
    fun `M send only the exposure W getBooleanDetails() {trackEvaluations off}`() = runTest {
        // The browser: "no flag evaluation events are sent and no RUM feature flag evaluations are added"
        start(provider(DEPENDENT_RULES_WIRE, trackEvaluations = false), usSubject())

        // When
        val details = OpenFeatureAPI.getClient().getBooleanDetails(GATE, false)

        // Then
        assertThat(details.value).isTrue()
        assertThat(sentExposures.map { it.substringBefore('|') }).containsExactly(LEAF, GATE)
        assertThat(exposureEvaluations.map { it.shouldSend() }).containsExactly(true, true)
        verify(mockTracking, never()).trackEvaluationEvent(any(), anyOrNull(), any(), anyOrNull(), any(), any())
        verify(mockTracking, never()).trackRumEvaluation(any(), any())
    }

    @Test
    fun `M record the exposure through the other provider W getBooleanDetails() {one provider records nothing}`() =
        runTest {
            // The browser: "A later evaluation of the same flag through another provider still records its exposure."
            start(provider(RULES_WIRE, recordExposures = false, trackEvaluations = false), usSubject())
            val silent = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)

            // When
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            OpenFeatureAPI.setProviderAndWait(provider(RULES_WIRE), usSubject(), dispatcher)
            val tracked = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)

            // Then
            assertThat(silent.value).isTrue()
            assertThat(tracked.metadata.getBoolean("__dd_exposure_cache_hit")).isFalse()
            assertThat(sentExposures).hasSize(1)
            assertThat(exposureEvaluations.map { it.isExposure }).containsExactly(false, true)
            verify(mockTracking).trackEvaluationEvent(eq(TEST_FLAG), any(), any(), isNull(), eq(false), eq(fakeNowMs))
            verify(mockTracking).trackRumEvaluation(TEST_FLAG, "on")
        }

    // endregion

    private fun provider(
        wire: String? = null,
        telemetryOptOut: Boolean = false,
        recordExposures: Boolean = true,
        trackEvaluations: Boolean = true
    ): DatadogCoreProvider {
        val provider = DatadogCoreProvider(
            sdkCore = mockSdkCore,
            enableEvaluationTelemetryOptOutParameter = telemetryOptOut,
            experimentationOptOutMode = ExperimentationOptOutMode.DISABLED,
            recordExposures = recordExposures,
            trackEvaluations = trackEvaluations,
            tracking = mockTracking
        )
        wire?.let { provider.setConfiguration(PortableFlagsConfiguration.fromString(it)) }
        return provider
    }

    private suspend fun TestScope.start(provider: DatadogCoreProvider, context: OpenFeatureEvaluationContext) {
        OpenFeatureAPI.setProviderAndWait(provider, context, UnconfinedTestDispatcher(testScheduler))
        OpenFeatureAPI.addHooks(listOf(ExposureHook { exposureEvaluations += it }))
    }

    private fun optedOutSubject(value: Value) = context(
        "user-1",
        "country" to Value.String("US"),
        "dd_evaluation_telemetry_opt_out" to value
    )

    /** The browser exposure cache's entry of an exposure, or null for an evaluation that is not an exposure. */
    private fun exposureEntry(invocation: InvocationOnMock): String? {
        val flag = invocation.getArgument<UnparsedFlag>(1)
        if (!flag.doLog || flag.allocationKey.isBlank() || flag.variationKey.isBlank()) return null
        val context = invocation.getArgument<EvaluationContext>(2)
        return listOf(
            invocation.getArgument<String>(0),
            context.targetingKey,
            context.attributes.toSortedMap().toString(),
            flag.allocationKey,
            flag.variationKey,
            flag.serialId,
            invocation.getArgument<String?>(3)
        ).joinToString("|")
    }

    private companion object {
        const val LATCH_TIMEOUT_S = 5L

        // The flags of DEPENDENT_RULES_WIRE.
        const val LEAF = "leaf"
        const val GATE = "gate"
        const val QUIET_GATE = "quiet-gate"
        const val BROKEN_GATE = "broken-gate"
        const val UNKNOWN_REASON = "unknown-reason"
    }
}
