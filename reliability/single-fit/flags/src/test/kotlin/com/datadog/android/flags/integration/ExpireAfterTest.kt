/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.stub.StubDataStoreHandler
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.core.stub.StubScheduledExecutorService
import com.datadog.android.flags.EvaluationContextCallback
import com.datadog.android.flags.Flags
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.FlagsExpiredException
import com.datadog.android.flags.FlagsStateListener
import com.datadog.android.flags.integration.FlagsClientTest.Companion.createStubSdkCore
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import com.datadog.android.flags.model.ResolutionReason
import com.datadog.android.internal.time.TimeProvider
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.util.concurrent.ScheduledExecutorService

/**
 * Covers [FlagsConfiguration.Builder.expireAfter]: the client stops serving flags that are older than the limit.
 */
@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class ExpireAfterTest {

    private lateinit var stubCore: StubSDKCore
    private val store = StubDataStoreHandler()
    private val scheduledExecutors = mutableListOf<StubScheduledExecutorService>()
    private val userMessages = mutableListOf<String>()
    private val states = mutableListOf<FlagsClientState>()
    private var nowMs = 0L

    // The device clock moves by this offset; the elapsed-time clock does not.
    private var wallOffsetMs = 0L
    private var failRequests = false
    private var onRequest: () -> Unit = {}
    private lateinit var testedClient: FlagsClient

    @LongForgery(min = 1_700_000_000_000L, max = 1_900_000_000_000L)
    var fakeStartMs: Long = 0L

    @LongForgery(min = 60_000L, max = 86_400_000L)
    var fakeExpireAfterMs: Long = 0L

    @BeforeEach
    fun `set up`(forge: Forge) {
        nowMs = fakeStartMs
        stubCore = createStubSdkCore(forge)
        stubCore.stubDataStore(Feature.FLAGS_FEATURE_NAME, store)
        stubCore.stubNetworkResponses { request ->
            onRequest()
            if (failRequests) null else response(request)
        }
    }

    @AfterEach
    fun `tear down`() {
        stubCore.stopFeatures()
    }

    @Test
    fun `M go to Error and return defaults W the timer runs {age reaches expireAfter}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeExpireAfterMs - 1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)

        // When
        advanceClock(1)

        // Then
        val state = testedClient.state.getCurrentState()
        assertThat((state as FlagsClientState.Error).error).isInstanceOf(FlagsExpiredException::class.java)
        assertThat(states).doesNotContain(FlagsClientState.Stale)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isFalse()
        assertThat(testedClient.resolve(FLAG_KEY, false).errorCode).isEqualTo(ErrorCode.GENERAL)
        assertThat(userMessages).anyMatch { it.contains("The flags expired") }
    }

    @Test
    fun `M fail the callback W setEvaluationContext() {response arrives past expireAfter}`() {
        // Given
        create(fakeExpireAfterMs)
        onRequest = { nowMs += fakeExpireAfterMs }
        var succeeded = false
        var failure: Throwable? = null
        val callback = object : EvaluationContextCallback {
            override fun onSuccess() {
                succeeded = true
            }

            override fun onFailure(error: Throwable) {
                failure = error
            }
        }

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), callback)

        // Then
        assertThat(succeeded).isFalse()
        assertThat(failure).isInstanceOf(FlagsExpiredException::class.java)
        assertThat(states).doesNotContain(FlagsClientState.Ready)
        assertThat(testedClient.state.getCurrentState().isExpiredError()).isTrue()
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isFalse()
    }

    @Test
    fun `M go to Error W the first fetch stalls {init timeout disabled}`() {
        // Given
        create(fakeExpireAfterMs, initTimeoutMs = 0L)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        var stateDuringFetch: FlagsClientState? = null
        failRequests = true
        onRequest = {
            advanceClock(fakeExpireAfterMs)
            stateDuringFetch = testedClient.state.getCurrentState()
        }
        create(fakeExpireAfterMs, initTimeoutMs = 0L)

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(stateDuringFetch?.isExpiredError()).isTrue()
    }

    @Test
    fun `M go to Error W resolveBooleanValue() {age reaches expireAfter before the timer runs}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        nowMs += fakeExpireAfterMs

        // When
        val value = testedClient.resolveBooleanValue(FLAG_KEY, false)

        // Then
        assertThat(value).isFalse()
        val state = testedClient.state.getCurrentState()
        assertThat((state as FlagsClientState.Error).error).isInstanceOf(FlagsExpiredException::class.java)
    }

    @Test
    fun `M go back to Ready W setEvaluationContext() {new response after expireAfter}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeExpireAfterMs)

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()
        advanceClock(fakeExpireAfterMs - 1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        advanceClock(1)
        assertThat(testedClient.state.getCurrentState()).isInstanceOf(FlagsClientState.Error::class.java)
    }

    @Test
    fun `M wait for the rest of expireAfter W the timer runs {Stale with cached flags}`(forge: Forge) {
        // Given
        val fakeStoredAgeMs = forge.aLong(min = 1L, max = fakeExpireAfterMs)
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        nowMs += fakeStoredAgeMs
        failRequests = true
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()

        // When
        advanceClock(fakeExpireAfterMs - fakeStoredAgeMs)

        // Then
        val state = testedClient.state.getCurrentState()
        assertThat((state as FlagsClientState.Error).error).isInstanceOf(FlagsExpiredException::class.java)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isFalse()
    }

    @Test
    fun `M not serve cached flags W resolveBooleanValue() {cache older than expireAfter}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        nowMs += fakeExpireAfterMs
        create(fakeExpireAfterMs)

        // When
        val value = testedClient.resolveBooleanValue(FLAG_KEY, false)

        // Then
        assertThat(value).isFalse()
    }

    @Test
    fun `M serve old flags W the clock advances {expireAfter not set}`() {
        // Given
        create(null)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // When
        advanceClock(fakeExpireAfterMs * 1_000)

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()
    }

    @Test
    fun `M change no state W the timer runs {feature stopped}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        states.clear()

        // When
        stubCore.stopFeatures()
        advanceClock(fakeExpireAfterMs)

        // Then
        assertThat(states).isEmpty()
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
    }

    @Test
    fun `M stay Error(FlagsExpiredException) W setEvaluationContext() fails {limit passes during the fetch}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        failRequests = true
        onRequest = { advanceClock(fakeExpireAfterMs) }
        states.clear()

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isFalse()
        assertThat(states).doesNotContain(FlagsClientState.Stale)
        assertThat(states.filter { it.isExpiredError() }).hasSize(1)
        assertThat(testedClient.state.getCurrentState().isExpiredError()).isTrue()
    }

    @Test
    fun `M go back to Ready W setEvaluationContext() {limit passes during a successful fetch}`(forge: Forge) {
        // Given
        val fakeRequestDurationMs = forge.aLong(min = 1L, max = fakeExpireAfterMs / 2)
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeExpireAfterMs - fakeRequestDurationMs)
        onRequest = { advanceClock(fakeRequestDurationMs) }
        states.clear()

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(states.filter { it.isExpiredError() }).hasSize(1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()
    }

    @Test
    fun `M count the age from the request W the timer runs {slow response}`(forge: Forge) {
        // Given
        val fakeRequestDurationMs = forge.aLong(min = 1L, max = fakeExpireAfterMs / 2)
        create(fakeExpireAfterMs)
        onRequest = { nowMs += fakeRequestDurationMs }
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        onRequest = {}
        advanceClock(fakeExpireAfterMs - fakeRequestDurationMs - 1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)

        // When
        advanceClock(1)

        // Then
        assertThat(testedClient.state.getCurrentState().isExpiredError()).isTrue()
    }

    @Test
    fun `M count the age of cached flags from the request W restart {slow response}`(forge: Forge) {
        // Given
        val fakeRequestDurationMs = forge.aLong(min = 1L, max = fakeExpireAfterMs / 2)
        create(fakeExpireAfterMs)
        onRequest = { nowMs += fakeRequestDurationMs }
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        onRequest = {}
        stubCore.stopFeatures()
        failRequests = true
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeExpireAfterMs - fakeRequestDurationMs - 1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)

        // When
        advanceClock(1)

        // Then
        assertThat(testedClient.state.getCurrentState().isExpiredError()).isTrue()
    }

    @Test
    fun `M go to Error W the timer runs {device clock moved back}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        wallOffsetMs = -10 * fakeExpireAfterMs

        // When
        advanceClock(fakeExpireAfterMs)

        // Then
        assertThat(testedClient.state.getCurrentState().isExpiredError()).isTrue()
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isFalse()
    }

    @Test
    fun `M restart the age W setEvaluationContext() {refresh before expireAfter}`(forge: Forge) {
        // Given
        val fakeRefreshAfterMs = forge.aLong(min = 1L, max = fakeExpireAfterMs)
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeRefreshAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // When
        advanceClock(fakeExpireAfterMs - 1)

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()
    }

    @Test
    fun `M return defaults W resolveBooleanValue() {expireAfter is 0}`() {
        // Given
        create(0L)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // When
        val value = testedClient.resolveBooleanValue(FLAG_KEY, false)

        // Then
        assertThat(value).isFalse()
        assertThat(testedClient.state.getCurrentState().isExpiredError()).isTrue()
    }

    @Test
    fun `M return defaults W resolveBooleanValue() {new context, cached flags older than expireAfter}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        nowMs += fakeExpireAfterMs
        create(fakeExpireAfterMs)
        var valueDuringFetch: Boolean? = null
        onRequest = { valueDuringFetch = testedClient.resolveBooleanValue(FLAG_KEY, false) }

        // When
        testedClient.setEvaluationContext(EvaluationContext(OTHER_TARGETING_KEY), null)

        // Then
        assertThat(valueDuringFetch).isFalse()
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()
    }

    // region staleAfter

    @Test
    fun `M serve with reason STALE then expire W the timers run {staleAfter less than expireAfter}`() {
        // Given
        create(expireAfterMs = fakeExpireAfterMs, staleAfterMs = fakeExpireAfterMs / 2)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        assertThat(testedClient.resolve(FLAG_KEY, false).reason).isEqualTo(ResolutionReason.TARGETING_MATCH)

        // When
        advanceClock(fakeExpireAfterMs / 2)
        val staleDetails = testedClient.resolve(FLAG_KEY, false)
        val staleState = testedClient.state.getCurrentState()
        advanceClock(fakeExpireAfterMs - fakeExpireAfterMs / 2)

        // Then
        assertThat(staleDetails.value).isTrue()
        assertThat(staleDetails.reason).isEqualTo(ResolutionReason.STALE)
        assertThat(staleDetails.errorCode).isNull()
        assertThat(staleState).isEqualTo(FlagsClientState.Stale)
        assertThat(states.count { it == FlagsClientState.Stale }).isEqualTo(1)
        assertThat(testedClient.state.getCurrentState().isExpiredError()).isTrue()
        assertThat(testedClient.resolve(FLAG_KEY, false).errorCode).isEqualTo(ErrorCode.GENERAL)
    }

    @Test
    fun `M go to Stale once W resolve() many times {age reaches staleAfter before the timer runs}`() {
        // Given
        create(expireAfterMs = null, staleAfterMs = fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        nowMs += fakeExpireAfterMs

        // When
        val reasons = List(3) { testedClient.resolve(FLAG_KEY, false).reason }

        // Then
        assertThat(reasons).containsOnly(ResolutionReason.STALE)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(states.count { it == FlagsClientState.Stale }).isEqualTo(1)
        assertThat(userMessages.count { it.contains("Flags reached `staleAfter`") }).isEqualTo(1)
    }

    @Test
    fun `M expire without a stale period W the timer runs {staleAfter equal to expireAfter}`() {
        // Given
        create(expireAfterMs = fakeExpireAfterMs, staleAfterMs = fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // When
        advanceClock(fakeExpireAfterMs)

        // Then
        assertThat(states).doesNotContain(FlagsClientState.Stale)
        assertThat(testedClient.state.getCurrentState().isExpiredError()).isTrue()
        assertThat(userMessages.count { it.contains("`staleAfter` is not less than `expireAfter`") }).isEqualTo(1)
    }

    @Test
    fun `M succeed as Stale W setEvaluationContext() {response arrives past staleAfter}`() {
        // Given
        create(expireAfterMs = fakeExpireAfterMs * 2, staleAfterMs = fakeExpireAfterMs)
        onRequest = { nowMs += fakeExpireAfterMs }
        var succeeded = false
        val callback = object : EvaluationContextCallback {
            override fun onSuccess() {
                succeeded = true
            }

            override fun onFailure(error: Throwable) = Unit
        }

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), callback)

        // Then
        assertThat(succeeded).isTrue()
        assertThat(states).doesNotContain(FlagsClientState.Ready)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(testedClient.resolve(FLAG_KEY, false).reason).isEqualTo(ResolutionReason.STALE)
    }

    @Test
    fun `M serve every value with reason STALE W resolve() {staleAfter is 0}`() {
        // Given
        create(expireAfterMs = null, staleAfterMs = 0L)

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        val details = testedClient.resolve(FLAG_KEY, false)
        assertThat(details.value).isTrue()
        assertThat(details.reason).isEqualTo(ResolutionReason.STALE)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
    }

    @Test
    fun `M go back to Ready W setEvaluationContext() {new response while Stale}`() {
        // Given
        create(expireAfterMs = null, staleAfterMs = fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeExpireAfterMs)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolve(FLAG_KEY, false).reason).isEqualTo(ResolutionReason.TARGETING_MATCH)
    }

    @Test
    fun `M stay Reconciling W the fetch stalls {served flags reach staleAfter}`() {
        // Given
        create(expireAfterMs = null, staleAfterMs = fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        var stateDuringFetch: FlagsClientState? = null
        var reasonDuringFetch: ResolutionReason? = null
        onRequest = {
            advanceClock(fakeExpireAfterMs)
            reasonDuringFetch = testedClient.resolve(FLAG_KEY, false).reason
            stateDuringFetch = testedClient.state.getCurrentState()
        }

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(stateDuringFetch).isEqualTo(FlagsClientState.Reconciling)
        assertThat(reasonDuringFetch).isEqualTo(ResolutionReason.STALE)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
    }

    // endregion

    private fun FlagsClientState.isExpiredError(): Boolean =
        (this as? FlagsClientState.Error)?.error is FlagsExpiredException

    @Test
    fun `M not serve cached flags W resolve() {stored request time not valid, staleAfter only}`() {
        // Given
        create(expireAfterMs = null, staleAfterMs = fakeExpireAfterMs)
        wallOffsetMs = -nowMs
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        wallOffsetMs = 0L
        create(expireAfterMs = null, staleAfterMs = fakeExpireAfterMs)

        // When
        val details = testedClient.resolve(FLAG_KEY, false)

        // Then
        assertThat(details.value).isFalse()
        assertThat(details.errorCode).isEqualTo(ErrorCode.PROVIDER_NOT_READY)
    }

    @Test
    fun `M return PROVIDER_NOT_READY W resolve() {cache older than expireAfter, no context set}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        nowMs += fakeExpireAfterMs
        create(fakeExpireAfterMs)

        // When
        val details = testedClient.resolve(FLAG_KEY, false)

        // Then
        assertThat(details.value).isFalse()
        assertThat(details.errorCode).isEqualTo(ErrorCode.PROVIDER_NOT_READY)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.NotReady)
    }

    @Test
    fun `M not publish an expiry W setEvaluationContext() {another subject, cache older than expireAfter}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        nowMs += fakeExpireAfterMs
        create(fakeExpireAfterMs)
        states.clear()
        var errorCodeDuringFetch: ErrorCode? = null
        onRequest = { errorCodeDuringFetch = testedClient.resolve(FLAG_KEY, false).errorCode }

        // When
        testedClient.setEvaluationContext(EvaluationContext(OTHER_TARGETING_KEY), null)

        // Then
        assertThat(errorCodeDuringFetch).isEqualTo(ErrorCode.PROVIDER_NOT_READY)
        assertThat(states.filter { it.isExpiredError() }).isEmpty()
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
    }

    @Test
    fun `M go to Error W the first fetch stalls {cache older than expireAfter, init timeout disabled}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        nowMs += fakeExpireAfterMs
        create(fakeExpireAfterMs, initTimeoutMs = 0L)
        var stateDuringFetch: FlagsClientState? = null
        onRequest = { stateDuringFetch = testedClient.state.getCurrentState() }

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(stateDuringFetch?.isExpiredError()).isTrue()
    }

    @Test
    fun `M go to Error W a later request stalls {cache older than expireAfter, earlier request failed}`() {
        // Given
        create(fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        nowMs += fakeExpireAfterMs
        create(fakeExpireAfterMs, initTimeoutMs = 0L)
        failRequests = true
        testedClient.setEvaluationContext(EvaluationContext(OTHER_TARGETING_KEY), null)
        var stateDuringFetch: FlagsClientState? = null
        onRequest = { stateDuringFetch = testedClient.state.getCurrentState() }

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(stateDuringFetch?.isExpiredError()).isTrue()
    }

    @Test
    fun `M notify Stale once W setEvaluationContext() {timeout fallback, response past staleAfter}`() {
        // Given
        create(expireAfterMs = fakeExpireAfterMs * 2, initTimeoutMs = 1_000L, staleAfterMs = fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        states.clear()
        create(expireAfterMs = fakeExpireAfterMs * 2, initTimeoutMs = 1_000L, staleAfterMs = fakeExpireAfterMs)
        onRequest = { advanceClock(fakeExpireAfterMs) }

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(states.count { it == FlagsClientState.Stale }).isEqualTo(1)
        assertThat(userMessages.count { it.contains("staleAfter") }).isEqualTo(1)
    }

    @Test
    fun `M stay Reconciling W a later request stalls {expiry already published}`() {
        // Given
        create(fakeExpireAfterMs, initTimeoutMs = 0L)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeExpireAfterMs)
        states.clear()
        var stateDuringFetch: FlagsClientState? = null
        onRequest = {
            testedClient.resolveBooleanValue(FLAG_KEY, false)
            stateDuringFetch = testedClient.state.getCurrentState()
        }
        failRequests = true

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(stateDuringFetch).isEqualTo(FlagsClientState.Reconciling)
    }

    @Test
    fun `M log the expiry once per episode W setEvaluationContext() {responses arrive past expireAfter}`() {
        // Given
        create(fakeExpireAfterMs)
        onRequest = { nowMs += fakeExpireAfterMs }

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        onRequest = {}
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeExpireAfterMs)

        // Then
        assertThat(userMessages.count { it.startsWith("The flags expired") }).isEqualTo(2)
    }

    @Test
    fun `M log staleAfter once W the age passes {Stale after a failed request}`() {
        // Given
        create(expireAfterMs = null, staleAfterMs = fakeExpireAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        failRequests = true
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        states.clear()
        userMessages.clear()

        // When
        advanceClock(fakeExpireAfterMs)
        testedClient.resolveBooleanValue(FLAG_KEY, false)

        // Then
        assertThat(states).isEmpty()
        assertThat(userMessages.count { it.contains("staleAfter") }).isEqualTo(1)
    }

    private fun advanceClock(deltaMs: Long) {
        nowMs += deltaMs
        scheduledExecutors.toList().forEach { it.runDueTasks() }
    }

    private fun create(expireAfterMs: Long?, initTimeoutMs: Long? = null, staleAfterMs: Long? = null) {
        val core = object : InternalSdkCore by stubCore {
            override val internalLogger: InternalLogger = object : InternalLogger by stubCore.internalLogger {
                override fun log(
                    level: InternalLogger.Level,
                    target: InternalLogger.Target,
                    messageBuilder: () -> String,
                    throwable: Throwable?,
                    onlyOnce: Boolean,
                    additionalProperties: Map<String, Any?>?
                ) {
                    if (target == InternalLogger.Target.USER) userMessages += messageBuilder()
                    stubCore.internalLogger.log(
                        level,
                        target,
                        messageBuilder,
                        throwable,
                        onlyOnce,
                        additionalProperties
                    )
                }
            }

            override val timeProvider = object : TimeProvider by stubCore.timeProvider {
                override fun getDeviceTimestampMillis() = nowMs + wallOffsetMs
                override fun getDeviceElapsedRealtimeMillis() = nowMs
            }

            override fun createScheduledExecutorService(executorContext: String): ScheduledExecutorService =
                StubScheduledExecutorService(executorContext) { nowMs }.also { scheduledExecutors += it }
        }
        val builder = FlagsConfiguration.Builder().trackExposures(false).trackEvaluations(false)
            .rumIntegrationEnabled(false).useCustomFlagEndpoint(ENDPOINT)
        expireAfterMs?.let { builder.expireAfter(it) }
        initTimeoutMs?.let { builder.initializationTimeout(it) }
        staleAfterMs?.let { builder.staleAfter(it) }
        Flags.enable(builder.build(), core)
        testedClient = FlagsClient.Builder(sdkCore = core).build()
        testedClient.state.addListener(
            object : FlagsStateListener {
                override fun onStateChanged(newState: FlagsClientState) {
                    states += newState
                }
            }
        )
    }

    private fun response(request: Request): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(RESPONSE_BODY.toResponseBody())
        .build()

    companion object {
        private const val TARGETING_KEY = "subject"
        private const val OTHER_TARGETING_KEY = "other-subject"
        private const val FLAG_KEY = "critical-demo"
        private const val ENDPOINT = "https://flags.example.test/assignments"
        private val RESPONSE_BODY = """
            {"data":{"attributes":{"flags":{"critical-demo":{
              "variationType":"boolean","variationValue":"true","doLog":false,
              "allocationKey":"test","variationKey":"on","reason":"TARGETING_MATCH","extraLogging":{}
            }}}}}
        """.trimIndent()
    }
}
