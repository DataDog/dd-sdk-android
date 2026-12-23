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
import com.datadog.android.flags.FlagsStateListener
import com.datadog.android.flags.integration.FlagsClientTest.Companion.createStubSdkCore
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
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
 * Covers [FlagsConfiguration.Builder.refetchAfter]: recent flags for the same context replace the request, in memory
 * and after a restart.
 */
@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class RefetchAfterTest {

    private lateinit var stubCore: StubSDKCore
    private val store = StubDataStoreHandler()
    private val scheduledExecutors = mutableListOf<StubScheduledExecutorService>()
    private val userMessages = mutableListOf<String>()
    private val states = mutableListOf<FlagsClientState>()
    private val requests = mutableListOf<Request>()
    private var nowMs = 0L

    // The device clock moves by this offset; the elapsed-time clock does not.
    private var wallOffsetMs = 0L
    private var rejectRequests = false
    private var onRequest: () -> Unit = {}
    private lateinit var testedClient: FlagsClient

    @LongForgery(min = 1_700_000_000_000L, max = 1_900_000_000_000L)
    var fakeStartMs: Long = 0L

    @LongForgery(min = 0L, max = REFETCH_AFTER_MS - 1L)
    var fakeAgeMs: Long = 0L

    @BeforeEach
    fun `set up`(forge: Forge) {
        nowMs = fakeStartMs
        stubCore = createCore(forge)
    }

    @AfterEach
    fun `tear down`() {
        stubCore.stopFeatures()
    }

    // region reuse

    @Test
    fun `M send a request each time W setEvaluationContext() {refetchAfter not set}`() {
        // Given
        create(refetchAfterMs = null)
        testedClient.setEvaluationContext(CONTEXT, null)

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M use the flags in memory without a request W setEvaluationContext() {same context}`() {
        // Given
        create()
        testedClient.setEvaluationContext(CONTEXT, null)
        advanceClock(fakeAgeMs)
        states.clear()
        var succeeded = false

        // When
        testedClient.setEvaluationContext(CONTEXT, successCallback { succeeded = true })

        // Then
        assertThat(requests).hasSize(1)
        assertThat(succeeded).isTrue()
        assertThat(states).containsExactly(FlagsClientState.Reconciling, FlagsClientState.Ready)
        assertThat(testedClient.resolve(FLAG_KEY, false).reason).isEqualTo(ResolutionReason.TARGETING_MATCH)
    }

    @Test
    fun `M send a request W setEvaluationContext() {flags in memory reach refetchAfter}`() {
        // Given
        create()
        testedClient.setEvaluationContext(CONTEXT, null)
        advanceClock(REFETCH_AFTER_MS)

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M send a request W setEvaluationContext() {different context}`() {
        // Given
        create()
        testedClient.setEvaluationContext(CONTEXT, null)

        // When
        testedClient.setEvaluationContext(OTHER_CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M use the cached flags without a request W setEvaluationContext() {restart, same context}`() {
        // Given
        create()
        testedClient.setEvaluationContext(CONTEXT, null)
        restart(afterMs = fakeAgeMs)

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(1)
        assertThat(testedClient.state.getCurrentState()).isEqualTo(FlagsClientState.Ready)
        val resolution = testedClient.resolve(FLAG_KEY, false)
        assertThat(resolution.value).isTrue()
        assertThat(resolution.reason).isEqualTo(ResolutionReason.CACHED)
    }

    @Test
    fun `M send a request W setEvaluationContext() {restart with another client token, env or site}`(forge: Forge) {
        // Given
        create()
        testedClient.setEvaluationContext(CONTEXT, null)
        stubCore.stopFeatures()
        stubCore = createCore(forge)
        nowMs += fakeAgeMs
        create()

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M send a request W setEvaluationContext() {restart with another flags endpoint}`() {
        // Given
        create()
        testedClient.setEvaluationContext(CONTEXT, null)
        stubCore.stopFeatures()
        nowMs += fakeAgeMs
        create(endpoint = OTHER_ENDPOINT)

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
        assertThat(requests.last().url.toString()).isEqualTo(OTHER_ENDPOINT)
    }

    @Test
    fun `M send a request W setEvaluationContext() {restart, cached flags at refetchAfter}`() {
        // Given
        create()
        testedClient.setEvaluationContext(CONTEXT, null)
        restart(afterMs = REFETCH_AFTER_MS)

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M send a request W setEvaluationContext() {restart, cached flags past staleAfter}`(forge: Forge) {
        // Given
        val fakeStaleAfterMs = forge.aLong(min = 1L, max = REFETCH_AFTER_MS)
        create(staleAfterMs = fakeStaleAfterMs)
        testedClient.setEvaluationContext(CONTEXT, null)
        restart(afterMs = fakeStaleAfterMs, staleAfterMs = fakeStaleAfterMs)

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M send a request W setEvaluationContext() {restart, cached flags past expireAfter}`(forge: Forge) {
        // Given
        val fakeExpireAfterMs = forge.aLong(min = 1L, max = REFETCH_AFTER_MS)
        create(expireAfterMs = fakeExpireAfterMs)
        testedClient.setEvaluationContext(CONTEXT, null)
        restart(afterMs = fakeExpireAfterMs, expireAfterMs = fakeExpireAfterMs)

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M use the flags until staleAfter W setEvaluationContext() {refetchAfter Long MAX_VALUE}`(forge: Forge) {
        // Given
        val fakeStaleAfterMs = forge.aLong(min = 2L, max = 86_400_000L)
        create(refetchAfterMs = Long.MAX_VALUE, staleAfterMs = fakeStaleAfterMs)
        testedClient.setEvaluationContext(CONTEXT, null)
        nowMs += fakeStaleAfterMs - 1L
        testedClient.setEvaluationContext(CONTEXT, null)
        assertThat(requests).hasSize(1)
        nowMs += 1L

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M count the age from the request W setEvaluationContext() {slow response}`(forge: Forge) {
        // Given
        val fakeResponseDurationMs = forge.aLong(min = 1L, max = REFETCH_AFTER_MS - 1L)
        create()
        onRequest = { nowMs += fakeResponseDurationMs }
        testedClient.setEvaluationContext(CONTEXT, null)
        onRequest = {}
        nowMs += REFETCH_AFTER_MS - fakeResponseDurationMs

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    // endregion

    // region clocks

    @Test
    fun `M send a request W setEvaluationContext() {device clock behind, flags in memory}`() {
        // Given
        create()
        testedClient.setEvaluationContext(CONTEXT, null)
        nowMs += REFETCH_AFTER_MS
        wallOffsetMs = fakeAgeMs - REFETCH_AFTER_MS

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M send a request W setEvaluationContext() {device clock set back after the restart}`() {
        // Given
        create()
        testedClient.setEvaluationContext(CONTEXT, null)
        restart(afterMs = 1L)
        nowMs += REFETCH_AFTER_MS
        wallOffsetMs = -REFETCH_AFTER_MS

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M send a request W setEvaluationContext() {restart, cached request time in the future}`() {
        // Given
        wallOffsetMs = REFETCH_AFTER_MS
        create()
        testedClient.setEvaluationContext(CONTEXT, null)
        wallOffsetMs = 0L
        restart(afterMs = 0L)

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    // endregion

    // region assignment authorization

    @Test
    fun `M send a request each time W setEvaluationContext() {context with an assignment token}`() {
        // Given
        create()
        testedClient.setEvaluationContext(TOKEN_CONTEXT, null)

        // When
        testedClient.setEvaluationContext(TOKEN_CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
        assertThat(requests.map { it.header(ASSIGNMENT_TOKEN_HEADER) }).containsOnly(ASSIGNMENT_TOKEN)
    }

    @Test
    fun `M send a request W setEvaluationContext() {flags received with an assignment token}`() {
        // Given
        create()
        testedClient.setEvaluationContext(TOKEN_CONTEXT, null)

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
        assertThat(requests.last().header(ASSIGNMENT_TOKEN_HEADER)).isNull()
    }

    @Test
    fun `M send a request W setEvaluationContext() {restart, flags received with an assignment token}`() {
        // Given
        create()
        testedClient.setEvaluationContext(TOKEN_CONTEXT, null)
        restart(afterMs = 1L)

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(2)
    }

    @Test
    fun `M send a request W setEvaluationContext() {flags kept after an authorization rejection}`() {
        // Given
        create()
        testedClient.setEvaluationContext(CONTEXT, null)
        rejectRequests = true
        testedClient.setEvaluationContext(TOKEN_CONTEXT, null)
        rejectRequests = false

        // When
        testedClient.setEvaluationContext(CONTEXT, null)

        // Then
        assertThat(requests).hasSize(3)
    }

    // endregion

    // region warnings

    @Test
    fun `M log a warning W Flags enable() {refetchAfter Long MAX_VALUE without a limit}`() {
        // When
        create(refetchAfterMs = Long.MAX_VALUE)

        // Then
        assertThat(userMessages).anyMatch { it.contains("never requested again") }
    }

    @Test
    fun `M log a warning W Flags enable() {refetchAfter not less than staleAfter}`() {
        // When
        create(staleAfterMs = REFETCH_AFTER_MS)

        // Then
        assertThat(userMessages).anyMatch { it.contains("is not less than `staleAfter` or `expireAfter`") }
    }

    // endregion

    private fun createCore(forge: Forge): StubSDKCore = createStubSdkCore(forge).apply {
        stubDataStore(Feature.FLAGS_FEATURE_NAME, store)
        stubNetworkResponses { request ->
            requests += request
            onRequest()
            if (rejectRequests) rejection(request) else response(request)
        }
    }

    private fun advanceClock(deltaMs: Long) {
        nowMs += deltaMs
        scheduledExecutors.toList().forEach { it.runDueTasks() }
    }

    private fun restart(afterMs: Long, staleAfterMs: Long? = null, expireAfterMs: Long? = null) {
        stubCore.stopFeatures()
        nowMs += afterMs
        create(staleAfterMs = staleAfterMs, expireAfterMs = expireAfterMs)
    }

    private fun create(
        refetchAfterMs: Long? = REFETCH_AFTER_MS,
        staleAfterMs: Long? = null,
        expireAfterMs: Long? = null,
        endpoint: String = ENDPOINT
    ) {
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
            .rumIntegrationEnabled(false).useCustomFlagEndpoint(endpoint)
        refetchAfterMs?.let { builder.refetchAfter(it) }
        staleAfterMs?.let { builder.staleAfter(it) }
        expireAfterMs?.let { builder.expireAfter(it) }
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

    private fun successCallback(onSuccess: () -> Unit) = object : EvaluationContextCallback {
        override fun onSuccess() = onSuccess()

        override fun onFailure(error: Throwable) = Unit
    }

    private fun response(request: Request): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(RESPONSE_BODY.toResponseBody())
        .build()

    private fun rejection(request: Request): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(401)
        .message("Unauthorized")
        .body(REJECTION_BODY.toResponseBody())
        .build()

    companion object {
        private const val REFETCH_AFTER_MS = 60_000L
        private const val FLAG_KEY = "critical-demo"
        private const val ENDPOINT = "https://flags.example.test/assignments"
        private const val OTHER_ENDPOINT = "https://other-flags.example.test/assignments"
        private const val ASSIGNMENT_TOKEN_ATTRIBUTE = "dd_assignment_token"
        private const val ASSIGNMENT_TOKEN_HEADER = "DD-Assignment-Token"
        private const val ASSIGNMENT_TOKEN = "header.payload.signature"
        private val CONTEXT = EvaluationContext("subject")
        private val OTHER_CONTEXT = EvaluationContext("other-subject")
        private val TOKEN_CONTEXT = EvaluationContext("subject", mapOf(ASSIGNMENT_TOKEN_ATTRIBUTE to ASSIGNMENT_TOKEN))
        private val RESPONSE_BODY = """
            {"data":{"attributes":{"flags":{"critical-demo":{
              "variationType":"boolean","variationValue":"true","doLog":false,
              "allocationKey":"test","variationKey":"on","reason":"TARGETING_MATCH","extraLogging":{}
            }}}}}
        """.trimIndent()
        private const val REJECTION_BODY = """{"errors":[{"code":"ASSIGNMENT_AUTHORIZATION_FAILED"}]}"""
    }
}
