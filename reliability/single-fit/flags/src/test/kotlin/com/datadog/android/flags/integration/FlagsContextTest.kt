/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration

import com.datadog.android.api.feature.Feature
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.flags.EvaluationContextCallback
import com.datadog.android.flags.Flags
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.FlagsInitializationTimeoutException
import com.datadog.android.flags.FlagsStateListener
import com.datadog.android.flags.integration.FlagsClientTest.Companion.createStubSdkCore
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.integration.tests.utils.DeferredDataStore
import com.datadog.android.flags.integration.tests.utils.FakeAssignment
import com.datadog.android.flags.integration.tests.utils.httpResponse
import com.datadog.android.flags.integration.tests.utils.precomputedAssignmentsBody
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import com.datadog.android.flags.model.ResolutionReason
import com.datadog.android.flags.openfeature.asOpenFeatureProvider
import dev.openfeature.kotlin.sdk.events.OpenFeatureProviderEvents
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class FlagsContextTest {
    private lateinit var stubSdkCore: StubSDKCore
    private lateinit var testedClient: FlagsClient
    private lateinit var fakeContext: EvaluationContext
    private lateinit var fakeAssignment: FakeAssignment
    private lateinit var fakeEndpoint: String
    private lateinit var fakeDataStore: DeferredDataStore
    private val firstFlags = mutableListOf<List<String>?>()

    @StringForgery
    lateinit var fakeFlagKey: String

    @BoolForgery
    var fakeValue: Boolean = false

    @BeforeEach
    fun setUp(forge: Forge) {
        fakeContext = EvaluationContext(forge.anAlphabeticalString())
        fakeAssignment =
            FakeAssignment("boolean", fakeValue, forge.anAlphabeticalString(), forge.anAlphabeticalString())
        fakeEndpoint = "https://${forge.anAlphabeticalString()}.com/precompute-assignments"
        fakeDataStore = DeferredDataStore()
        stubSdkCore = createStubSdkCore(forge)
        buildClient()
    }

    @AfterEach
    fun tearDown() {
        stubSdkCore.stopFeatures()
    }

    @ParameterizedTest
    @EnumSource(FetchFailure::class)
    fun `M retain matching flags W setEvaluationContext() {refresh fails}`(failure: FetchFailure) {
        // Given
        installFlags()
        stubFailure(failure)

        // When
        testedClient.setEvaluationContext(fakeContext)

        // Then
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)).isEqualTo(fakeValue)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(firstFlags).containsExactly(listOf(fakeFlagKey))
    }

    @ParameterizedTest
    @EnumSource(FetchFailure::class)
    fun `M return default W setEvaluationContext() {different targeting key fails}`(
        failure: FetchFailure,
        @StringForgery fakeOtherTargetingKey: String
    ) {
        // Given
        installFlags()
        stubFailure(failure)

        // When
        testedClient.setEvaluationContext(fakeContext.copy(targetingKey = fakeOtherTargetingKey))

        // Then
        assertDefaultAfterFailedSwitch()
    }

    @ParameterizedTest
    @EnumSource(FetchFailure::class)
    fun `M return default W setEvaluationContext() {different attributes fail}`(
        failure: FetchFailure,
        @StringForgery fakeAttributeKey: String,
        @StringForgery fakeAttributeValue: String
    ) {
        // Given
        installFlags()
        stubFailure(failure)

        // When
        testedClient.setEvaluationContext(fakeContext.copy(attributes = mapOf(fakeAttributeKey to fakeAttributeValue)))

        // Then
        assertDefaultAfterFailedSwitch()
    }

    @Test
    fun `M wait for first flags W setEvaluationContext() {initial fetch fails}`(
        @BoolForgery malformedResponse: Boolean
    ) {
        // Given
        stubFailure(if (malformedResponse) FetchFailure.MALFORMED_RESPONSE else FetchFailure.NETWORK)

        // When
        testedClient.setEvaluationContext(fakeContext)

        // Then
        assertThat(firstFlags).isEmpty()
        val details = testedClient.resolve(fakeFlagKey, !fakeValue)
        assertThat(details.value).isEqualTo(!fakeValue)
        assertThat(details.errorCode).isEqualTo(ErrorCode.PROVIDER_NOT_READY)
    }

    @Test
    fun `M deliver first flags once W setEvaluationContext() {empty success after failure}`() {
        // Given
        stubFailure(FetchFailure.NETWORK)
        testedClient.setEvaluationContext(fakeContext)
        stubAssignments(emptyMap())

        // When
        testedClient.setEvaluationContext(fakeContext)
        testedClient.setEvaluationContext(fakeContext)

        // Then
        assertThat(firstFlags).containsExactly(emptyList())
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
    }

    @ParameterizedTest
    @EnumSource(FetchFailure::class)
    fun `M reject old cached flags W completeReads() {different context failed}`(
        failure: FetchFailure,
        @StringForgery fakeOtherTargetingKey: String,
        forge: Forge
    ) {
        // Given
        restartWithPendingCache(forge)
        stubFailure(failure)
        testedClient.setEvaluationContext(EvaluationContext(fakeOtherTargetingKey))

        // When
        fakeDataStore.completeReads()

        // Then
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)).isEqualTo(!fakeValue)
        assertThat(firstFlags).isEmpty()
    }

    @ParameterizedTest
    @EnumSource(CacheArrival::class)
    fun `M expose stale cached flags W setEvaluationContext() + completeReads() {same context fails}`(
        arrival: CacheArrival,
        forge: Forge
    ) = runBlocking<Unit> {
        // Given
        restartWithPendingCache(forge)
        val provider = testedClient.asOpenFeatureProvider()
        val events = async(Dispatchers.Unconfined) {
            provider.observe().take(if (arrival.beforeFailure) 1 else 2).toList()
        }
        var failures = 0
        var successes = 0
        val callback = object : EvaluationContextCallback {
            override fun onSuccess() { successes++ }
            override fun onFailure(error: Throwable) { failures++ }
        }
        stubSdkCore.stubNetworkResponses {
            if (arrival.beforeFailure) fakeDataStore.completeReads()
            if (arrival.malformed) httpResponse(it, body = "{ invalid json }") else null
        }

        // When
        testedClient.setEvaluationContext(fakeContext, callback)
        fakeDataStore.completeReads()

        // Then
        assertThat(testedClient.resolve(fakeFlagKey, !fakeValue).reason).isEqualTo(ResolutionReason.CACHED)
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)).isEqualTo(fakeValue)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(firstFlags).containsExactly(listOf(fakeFlagKey))
        assertThat(failures).isEqualTo(1)
        assertThat(successes).isZero()
        val observedEvents = withTimeout(5_000) { events.await() }
        assertThat(observedEvents.last()).isInstanceOf(OpenFeatureProviderEvents.ProviderStale::class.java)
        if (!arrival.beforeFailure) {
            assertThat(observedEvents.first()).isInstanceOf(OpenFeatureProviderEvents.ProviderError::class.java)
        }
        assertThat(provider.getBooleanEvaluation(fakeFlagKey, !fakeValue, null).value).isEqualTo(fakeValue)
    }

    @ParameterizedTest
    @EnumSource(FetchFailure::class)
    fun `M recover matching cache W setEvaluationContext() + completeReads() {another context succeeded}`(
        failure: FetchFailure,
        @StringForgery fakeOtherTargetingKey: String,
        forge: Forge
    ) = runBlocking<Unit> {
        // Given
        restartWithPendingCache(forge)
        stubAssignments(mapOf(fakeFlagKey to fakeAssignment.copy(variationValue = !fakeValue)))
        testedClient.setEvaluationContext(EvaluationContext(fakeOtherTargetingKey))
        val provider = testedClient.asOpenFeatureProvider()
        val events = async(Dispatchers.Unconfined) {
            provider.observe().take(3).toList()
        }
        stubFailure(failure)

        // When
        testedClient.setEvaluationContext(fakeContext)
        fakeDataStore.completeReads()

        // Then
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)).isEqualTo(fakeValue)
        assertThat(testedClient.resolve(fakeFlagKey, !fakeValue).reason).isEqualTo(ResolutionReason.CACHED)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(firstFlags).containsExactly(listOf(fakeFlagKey))
        val observedEvents = withTimeout(5_000) { events.await() }
        assertThat(observedEvents.last()).isInstanceOf(OpenFeatureProviderEvents.ProviderStale::class.java)
        assertThat(observedEvents[0]).isInstanceOf(OpenFeatureProviderEvents.ProviderReady::class.java)
        assertThat(observedEvents[1]).isInstanceOf(OpenFeatureProviderEvents.ProviderError::class.java)
        assertThat(provider.getBooleanEvaluation(fakeFlagKey, !fakeValue, null).value).isEqualTo(fakeValue)
    }

    @ParameterizedTest
    @EnumSource(FetchFailure::class)
    fun `M recover empty cached configuration W completeReads() {fetch failed}`(
        failure: FetchFailure,
        forge: Forge
    ) = runBlocking<Unit> {
        // Given
        stubAssignments(emptyMap())
        testedClient.setEvaluationContext(fakeContext)
        fakeDataStore.deferReads = true
        restartSdkCore(forge)
        buildClient()
        stubFailure(failure)
        testedClient.setEvaluationContext(fakeContext)
        val provider = testedClient.asOpenFeatureProvider()
        val events = async(Dispatchers.Unconfined) { provider.observe().take(2).toList() }

        // When
        fakeDataStore.completeReads()

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(testedClient.resolve(fakeFlagKey, fakeValue).errorCode).isEqualTo(ErrorCode.FLAG_NOT_FOUND)
        assertThat(firstFlags).containsExactly(emptyList())
        val observed = withTimeout(5_000) { events.await() }
        assertThat(observed.first()).isInstanceOf(OpenFeatureProviderEvents.ProviderError::class.java)
        assertThat(observed.last()).isInstanceOf(OpenFeatureProviderEvents.ProviderStale::class.java)
    }

    @Test
    fun `M retain first cache keys W completeReads() {stale listener installs another context}`(
        @StringForgery fakeOtherTargetingKey: String,
        @StringForgery fakeOtherFlagKey: String,
        forge: Forge
    ) {
        // Given
        restartWithPendingCache(forge)
        stubFailure(FetchFailure.NETWORK)
        testedClient.setEvaluationContext(fakeContext)
        testedClient.state.addListener(object : FlagsStateListener {
            override fun onStateChanged(newState: FlagsClientState) {
                if (newState == FlagsClientState.Stale) {
                    stubAssignments(mapOf(fakeOtherFlagKey to fakeAssignment))
                    testedClient.setEvaluationContext(EvaluationContext(fakeOtherTargetingKey))
                }
            }
        })

        // When
        fakeDataStore.completeReads()

        // Then
        assertThat(firstFlags).containsExactly(listOf(fakeFlagKey))
        assertThat(testedClient.resolveBooleanValue(fakeOtherFlagKey, !fakeValue)).isEqualTo(fakeValue)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
    }

    @Test
    fun `M retain network flags W completeReads() {matching context already succeeded}`(forge: Forge) {
        // Given
        restartWithPendingCache(forge)
        stubAssignments(mapOf(fakeFlagKey to fakeAssignment.copy(variationValue = !fakeValue)))
        testedClient.setEvaluationContext(fakeContext)

        // When
        fakeDataStore.completeReads()

        // Then
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, fakeValue)).isEqualTo(!fakeValue)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(firstFlags).containsExactly(listOf(fakeFlagKey))
    }

    @ParameterizedTest
    @EnumSource(FetchFailure::class)
    fun `M deliver first flags once W setEvaluationContext() {success after rejected cache}`(
        failure: FetchFailure,
        @StringForgery fakeOtherTargetingKey: String,
        @StringForgery fakeNewFlagKey: String,
        forge: Forge
    ) {
        // Given
        restartWithPendingCache(forge)
        val fakeNewContext = EvaluationContext(fakeOtherTargetingKey)
        stubFailure(failure)
        testedClient.setEvaluationContext(fakeNewContext)
        fakeDataStore.completeReads()
        stubAssignments(mapOf(fakeNewFlagKey to fakeAssignment))

        // When
        testedClient.setEvaluationContext(fakeNewContext)
        testedClient.setEvaluationContext(fakeNewContext)

        // Then
        assertThat(firstFlags).containsExactly(listOf(fakeNewFlagKey))
        assertThat(testedClient.resolveBooleanValue(fakeNewFlagKey, !fakeValue)).isEqualTo(fakeValue)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
    }

    @Test
    fun `M preserve disk cache W build() {previous context switch failed}`(
        @StringForgery fakeOtherTargetingKey: String,
        forge: Forge
    ) {
        // Given
        installFlags()
        stubFailure(FetchFailure.NETWORK)
        testedClient.setEvaluationContext(EvaluationContext(fakeOtherTargetingKey))
        restartSdkCore(forge)

        // When
        buildClient()

        // Then
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)).isEqualTo(fakeValue)
        assertThat(testedClient.resolve(fakeFlagKey, !fakeValue).reason).isEqualTo(ResolutionReason.CACHED)
    }

    @Test
    fun `M recover cache for new context W setEvaluationContext() {previous request failed}`(forge: Forge) {
        // Given
        restartWithPendingCache(forge)
        stubFailure(FetchFailure.NETWORK)
        testedClient.setEvaluationContext(EvaluationContext(forge.anAlphabeticalString()))
        stubSdkCore.stubNetworkResponses {
            fakeDataStore.completeReads()
            null
        }

        // When
        testedClient.setEvaluationContext(fakeContext)

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)).isEqualTo(fakeValue)
        assertThat(firstFlags).containsExactly(listOf(fakeFlagKey))
    }

    @Test
    fun `M reject mismatched cache after timeout W setEvaluationContext() + completeReads()`(forge: Forge) {
        // Given
        installFlags()
        fakeDataStore.deferReads = true
        restartSdkCore(forge)
        buildClient(timeoutMs = 1_000)
        val nextContext = EvaluationContext(forge.anAlphabeticalString())
        var stateAfterCache: FlagsClientState? = null
        var firstFlagsAfterCache: List<List<String>?>? = null
        var valueAfterCache: Boolean? = null
        stubSdkCore.stubNetworkResponses {
            stubSdkCore.advanceTimeBy(1_000)
            fakeDataStore.completeReads()
            stateAfterCache = testedClient.state.getCurrentState()
            firstFlagsAfterCache = firstFlags.toList()
            valueAfterCache = testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)
            httpResponse(it, body = precomputedAssignmentsBody(mapOf(fakeFlagKey to fakeAssignment)))
        }

        // When
        testedClient.setEvaluationContext(nextContext)

        // Then
        assertThat(stateAfterCache).isInstanceOf(FlagsClientState.Error::class.java)
        assertThat(firstFlagsAfterCache).isEmpty()
        assertThat(valueAfterCache).isEqualTo(!fakeValue)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)).isEqualTo(fakeValue)
        assertThat(firstFlags).containsExactly(listOf(fakeFlagKey))
    }

    @Test
    fun `M recover matching cache W completeReads() {superseded request timed out}`(forge: Forge) {
        // Given
        installFlags()
        fakeDataStore.deferReads = true
        restartSdkCore(forge)
        buildClient(timeoutMs = 1_000)
        var timeoutError: Throwable? = null
        val callback = object : EvaluationContextCallback {
            override fun onSuccess() {}
            override fun onFailure(error: Throwable) { timeoutError = error }
        }
        var startedNewerRequest = false
        stubSdkCore.stubNetworkResponses {
            if (!startedNewerRequest) {
                startedNewerRequest = true
                // The matching request fails while the startup cache is still loading.
                testedClient.setEvaluationContext(fakeContext)
                stubSdkCore.advanceTimeBy(1_000)
            }
            null
        }

        // When
        testedClient.setEvaluationContext(EvaluationContext(forge.anAlphabeticalString()), callback)
        fakeDataStore.completeReads()

        // Then
        assertThat(timeoutError).isInstanceOf(FlagsInitializationTimeoutException::class.java)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)).isEqualTo(fakeValue)
        assertThat(firstFlags).containsExactly(listOf(fakeFlagKey))
    }

    @Test
    fun `M recover empty cached configuration W completeReads() {initialization timed out}`(forge: Forge) {
        // Given
        stubAssignments(emptyMap())
        testedClient.setEvaluationContext(fakeContext)
        fakeDataStore.deferReads = true
        restartSdkCore(forge)
        buildClient(timeoutMs = 1_000)
        var timeoutError: Throwable? = null
        val callback = object : EvaluationContextCallback {
            override fun onSuccess() {}
            override fun onFailure(error: Throwable) { timeoutError = error }
        }
        stubSdkCore.stubNetworkResponses {
            stubSdkCore.advanceTimeBy(1_000)
            null
        }
        testedClient.setEvaluationContext(fakeContext, callback)
        assertThat(testedClient.state.getCurrentState()).isInstanceOf(FlagsClientState.Error::class.java)

        // When
        fakeDataStore.completeReads()

        // Then
        assertThat(timeoutError).isInstanceOf(FlagsInitializationTimeoutException::class.java)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(testedClient.resolve(fakeFlagKey, fakeValue).errorCode).isEqualTo(ErrorCode.FLAG_NOT_FOUND)
        assertThat(firstFlags).containsExactly(emptyList())
    }

    @Test
    fun `M retain newer assignments W setEvaluationContext() {older failure after reentrant request}`(
        @StringForgery fakeNewerTargetingKey: String
    ) {
        // Given
        val newerContext = EvaluationContext(fakeNewerTargetingKey)
        var failure: Throwable? = null
        val callback = object : EvaluationContextCallback {
            override fun onSuccess() {}
            override fun onFailure(error: Throwable) { failure = error }
        }
        var startedNewerRequest = false
        testedClient.state.addListener(object : FlagsStateListener {
            override fun onStateChanged(newState: FlagsClientState) {
                if (newState == FlagsClientState.Reconciling && !startedNewerRequest) {
                    startedNewerRequest = true
                    stubAssignments(mapOf(fakeFlagKey to fakeAssignment))
                    testedClient.setEvaluationContext(newerContext)
                    stubFailure(FetchFailure.NETWORK)
                }
            }
        })
        stubFailure(FetchFailure.NETWORK)

        // When
        testedClient.setEvaluationContext(fakeContext, callback)

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)).isEqualTo(fakeValue)
        assertThat(firstFlags).containsExactly(listOf(fakeFlagKey))
        assertThat(failure).isNotNull()
    }

    private fun buildClient(timeoutMs: Long = 0) {
        stubSdkCore.stubDataStore(Feature.FLAGS_FEATURE_NAME, fakeDataStore)
        Flags.enable(
            FlagsConfiguration.Builder().useCustomFlagEndpoint(fakeEndpoint)
                .initializationTimeout(timeoutMs).trackEvaluations(false).trackExposures(false).build(),
            stubSdkCore
        )
        testedClient = FlagsClient.Builder(sdkCore = stubSdkCore).build()
        testedClient.onFirstFlags { firstFlags.add(it.flagsChanged) }
    }

    private fun installFlags() {
        stubAssignments(mapOf(fakeFlagKey to fakeAssignment))
        testedClient.setEvaluationContext(fakeContext)
    }

    private fun restartWithPendingCache(forge: Forge) {
        installFlags()
        fakeDataStore.deferReads = true
        restartSdkCore(forge)
        buildClient()
    }

    private fun restartSdkCore(forge: Forge) {
        stubSdkCore.stopFeatures()
        stubSdkCore = createStubSdkCore(forge)
        firstFlags.clear()
    }

    private fun stubAssignments(assignments: Map<String, FakeAssignment>) {
        stubSdkCore.stubNetworkResponses { httpResponse(it, body = precomputedAssignmentsBody(assignments)) }
    }

    private fun stubFailure(failure: FetchFailure) {
        stubSdkCore.stubNetworkResponses {
            when (failure) {
                FetchFailure.NETWORK -> null
                FetchFailure.MALFORMED_RESPONSE -> httpResponse(it, body = "{ invalid json }")
            }
        }
    }

    private fun assertDefaultAfterFailedSwitch() {
        assertThat(testedClient.resolveBooleanValue(fakeFlagKey, !fakeValue)).isEqualTo(!fakeValue)
        assertThat(testedClient.state.getCurrentState()).isInstanceOf(FlagsClientState.Error::class.java)
        assertThat(firstFlags).containsExactly(listOf(fakeFlagKey))
    }

    internal enum class FetchFailure { NETWORK, MALFORMED_RESPONSE }

    internal enum class CacheArrival(val beforeFailure: Boolean, val malformed: Boolean) {
        BEFORE_NETWORK_FAILURE(true, false),
        AFTER_NETWORK_FAILURE(false, false),
        BEFORE_INVALID_RESPONSE(true, true),
        AFTER_INVALID_RESPONSE(false, true)
    }
}
