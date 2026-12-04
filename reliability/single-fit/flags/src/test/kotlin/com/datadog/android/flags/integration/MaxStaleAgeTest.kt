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
import com.datadog.android.flags.FlagsMaxStaleAgeException
import com.datadog.android.flags.FlagsStateListener
import com.datadog.android.flags.integration.FlagsClientTest.Companion.createStubSdkCore
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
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
 * Covers [FlagsConfiguration.Builder.maxStaleAge]: the client stops serving flags that are older than the limit.
 */
@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class MaxStaleAgeTest {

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
    var fakeMaxStaleAgeMs: Long = 0L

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
    fun `M go to Error and return defaults W the timer runs {age reaches maxStaleAge}`() {
        // Given
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeMaxStaleAgeMs - 1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)

        // When
        advanceClock(1)

        // Then
        val state = testedClient.state.getCurrentState()
        assertThat((state as FlagsClientState.Error).error).isInstanceOf(FlagsMaxStaleAgeException::class.java)
        assertThat(states).doesNotContain(FlagsClientState.Stale)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isFalse()
        assertThat(testedClient.resolve(FLAG_KEY, false).errorCode).isEqualTo(ErrorCode.GENERAL)
        assertThat(userMessages).anyMatch { it.contains("maximum stale age") }
    }

    @Test
    fun `M fail the callback W setEvaluationContext() {response arrives past maxStaleAge}`() {
        // Given
        create(fakeMaxStaleAgeMs)
        onRequest = { nowMs += fakeMaxStaleAgeMs }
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
        assertThat(failure).isInstanceOf(FlagsMaxStaleAgeException::class.java)
        assertThat(states).doesNotContain(FlagsClientState.Ready)
        assertThat(testedClient.state.getCurrentState().isMaxStaleAgeError()).isTrue()
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isFalse()
    }

    @Test
    fun `M go to Error W the first fetch stalls {init timeout disabled}`() {
        // Given
        create(fakeMaxStaleAgeMs, initTimeoutMs = 0L)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        var stateDuringFetch: FlagsClientState? = null
        failRequests = true
        onRequest = {
            advanceClock(fakeMaxStaleAgeMs)
            stateDuringFetch = testedClient.state.getCurrentState()
        }
        create(fakeMaxStaleAgeMs, initTimeoutMs = 0L)

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(stateDuringFetch?.isMaxStaleAgeError()).isTrue()
    }

    @Test
    fun `M go to Error W resolveBooleanValue() {age reaches maxStaleAge before the timer runs}`() {
        // Given
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        nowMs += fakeMaxStaleAgeMs

        // When
        val value = testedClient.resolveBooleanValue(FLAG_KEY, false)

        // Then
        assertThat(value).isFalse()
        val state = testedClient.state.getCurrentState()
        assertThat((state as FlagsClientState.Error).error).isInstanceOf(FlagsMaxStaleAgeException::class.java)
    }

    @Test
    fun `M go back to Ready W setEvaluationContext() {new response after maxStaleAge}`() {
        // Given
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeMaxStaleAgeMs)

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()
        advanceClock(fakeMaxStaleAgeMs - 1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        advanceClock(1)
        assertThat(testedClient.state.getCurrentState()).isInstanceOf(FlagsClientState.Error::class.java)
    }

    @Test
    fun `M wait for the rest of maxStaleAge W the timer runs {Stale with cached flags}`(forge: Forge) {
        // Given
        val fakeStoredAgeMs = forge.aLong(min = 1L, max = fakeMaxStaleAgeMs)
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        nowMs += fakeStoredAgeMs
        failRequests = true
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()

        // When
        advanceClock(fakeMaxStaleAgeMs - fakeStoredAgeMs)

        // Then
        val state = testedClient.state.getCurrentState()
        assertThat((state as FlagsClientState.Error).error).isInstanceOf(FlagsMaxStaleAgeException::class.java)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isFalse()
    }

    @Test
    fun `M not serve cached flags W resolveBooleanValue() {cache older than maxStaleAge}`() {
        // Given
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        nowMs += fakeMaxStaleAgeMs
        create(fakeMaxStaleAgeMs)

        // When
        val value = testedClient.resolveBooleanValue(FLAG_KEY, false)

        // Then
        assertThat(value).isFalse()
    }

    @Test
    fun `M serve old flags W the clock advances {maxStaleAge not set}`() {
        // Given
        create(null)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // When
        advanceClock(fakeMaxStaleAgeMs * 1_000)

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()
    }

    @Test
    fun `M change no state W the timer runs {feature stopped}`() {
        // Given
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        states.clear()

        // When
        stubCore.stopFeatures()
        advanceClock(fakeMaxStaleAgeMs)

        // Then
        assertThat(states).isEmpty()
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
    }

    @Test
    fun `M stay Error(FlagsMaxStaleAgeException) W setEvaluationContext() fails {limit passes during the fetch}`() {
        // Given
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        failRequests = true
        onRequest = { advanceClock(fakeMaxStaleAgeMs) }
        states.clear()

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isFalse()
        assertThat(states).doesNotContain(FlagsClientState.Stale)
        assertThat(states.filter { it.isMaxStaleAgeError() }).hasSize(1)
        assertThat(testedClient.state.getCurrentState().isMaxStaleAgeError()).isTrue()
    }

    @Test
    fun `M go back to Ready W setEvaluationContext() {limit passes during a successful fetch}`(forge: Forge) {
        // Given
        val fakeRequestDurationMs = forge.aLong(min = 1L, max = fakeMaxStaleAgeMs / 2)
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeMaxStaleAgeMs - fakeRequestDurationMs)
        onRequest = { advanceClock(fakeRequestDurationMs) }
        states.clear()

        // When
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // Then
        assertThat(states.filter { it.isMaxStaleAgeError() }).hasSize(1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()
    }

    @Test
    fun `M count the age from the request W the timer runs {slow response}`(forge: Forge) {
        // Given
        val fakeRequestDurationMs = forge.aLong(min = 1L, max = fakeMaxStaleAgeMs / 2)
        create(fakeMaxStaleAgeMs)
        onRequest = { nowMs += fakeRequestDurationMs }
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        onRequest = {}
        advanceClock(fakeMaxStaleAgeMs - fakeRequestDurationMs - 1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)

        // When
        advanceClock(1)

        // Then
        assertThat(testedClient.state.getCurrentState().isMaxStaleAgeError()).isTrue()
    }

    @Test
    fun `M count the age of cached flags from the request W restart {slow response}`(forge: Forge) {
        // Given
        val fakeRequestDurationMs = forge.aLong(min = 1L, max = fakeMaxStaleAgeMs / 2)
        create(fakeMaxStaleAgeMs)
        onRequest = { nowMs += fakeRequestDurationMs }
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        onRequest = {}
        stubCore.stopFeatures()
        failRequests = true
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeMaxStaleAgeMs - fakeRequestDurationMs - 1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Stale)

        // When
        advanceClock(1)

        // Then
        assertThat(testedClient.state.getCurrentState().isMaxStaleAgeError()).isTrue()
    }

    @Test
    fun `M go to Error W the timer runs {device clock moved back}`() {
        // Given
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        wallOffsetMs = -10 * fakeMaxStaleAgeMs

        // When
        advanceClock(fakeMaxStaleAgeMs)

        // Then
        assertThat(testedClient.state.getCurrentState().isMaxStaleAgeError()).isTrue()
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isFalse()
    }

    @Test
    fun `M restart the age W setEvaluationContext() {refresh before maxStaleAge}`(forge: Forge) {
        // Given
        val fakeRefreshAfterMs = forge.aLong(min = 1L, max = fakeMaxStaleAgeMs)
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        advanceClock(fakeRefreshAfterMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // When
        advanceClock(fakeMaxStaleAgeMs - 1)

        // Then
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()
    }

    @Test
    fun `M return defaults W resolveBooleanValue() {maxStaleAge is 0}`() {
        // Given
        create(0L)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)

        // When
        val value = testedClient.resolveBooleanValue(FLAG_KEY, false)

        // Then
        assertThat(value).isFalse()
        assertThat(testedClient.state.getCurrentState().isMaxStaleAgeError()).isTrue()
    }

    @Test
    fun `M return defaults W resolveBooleanValue() {new context, cached flags older than maxStaleAge}`() {
        // Given
        create(fakeMaxStaleAgeMs)
        testedClient.setEvaluationContext(EvaluationContext(TARGETING_KEY), null)
        stubCore.stopFeatures()
        nowMs += fakeMaxStaleAgeMs
        create(fakeMaxStaleAgeMs)
        var valueDuringFetch: Boolean? = null
        onRequest = { valueDuringFetch = testedClient.resolveBooleanValue(FLAG_KEY, false) }

        // When
        testedClient.setEvaluationContext(EvaluationContext(OTHER_TARGETING_KEY), null)

        // Then
        assertThat(valueDuringFetch).isFalse()
        assertThat(testedClient.resolveBooleanValue(FLAG_KEY, false)).isTrue()
    }

    private fun FlagsClientState.isMaxStaleAgeError(): Boolean =
        (this as? FlagsClientState.Error)?.error is FlagsMaxStaleAgeException

    private fun advanceClock(deltaMs: Long) {
        nowMs += deltaMs
        scheduledExecutors.toList().forEach { it.runDueTasks() }
    }

    private fun create(maxStaleAgeMs: Long?, initTimeoutMs: Long? = null) {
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
        maxStaleAgeMs?.let { builder.maxStaleAge(it) }
        initTimeoutMs?.let { builder.initializationTimeout(it) }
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
