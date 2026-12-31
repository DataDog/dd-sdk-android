/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.integration

import com.datadog.android.DatadogSite
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureContextUpdateReceiver
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.api.storage.datastore.DataStoreWriteCallback
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.internal.persistence.Deserializer
import com.datadog.android.core.persistence.Serializer
import com.datadog.android.core.stub.StubDataStoreHandler
import com.datadog.android.core.stub.StubExecutorService
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.core.stub.StubScheduledExecutorService
import com.datadog.android.flags.EvaluationContextCallback
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.Flags
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.FlagsResponseSigningException
import com.datadog.android.flags.FlagsStateListener
import com.datadog.android.flags.ResponseSigningFailureReason
import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.integration.FlagsClientTest.Companion.createStubSdkCore
import com.datadog.android.flags.integration.tests.utils.responseSigningWithTestRoots
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import com.datadog.android.flags.openfeature.asOpenFeatureProvider
import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.time.TimeProvider
import com.google.gson.JsonParser
import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.OpenFeatureStatus
import dev.openfeature.kotlin.sdk.events.OpenFeatureProviderEvents
import fr.xgouchet.elmyr.Forge
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import okhttp3.Call
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService

/**
 * Harness for [ResponseSigningClientTest]: a stub core with a controllable wall clock and elapsed clock, a manual
 * network queue, a recording data store and a canonical signer that answers each flags request.
 */
internal abstract class ResponseSigningClientTestBase {
    lateinit var fakeDatadogContext: DatadogContext
    lateinit var stubCore: StubSDKCore
    val store = RecordingStore()
    val queue = ArrayDeque<Runnable>()
    var now = CanonicalResponseSigner.now

    // Scheduled timers and the elapsed realtime clock run on elapsed time; a wall-clock step changes only now.
    var elapsedShift = 0L
    var coreContextReads = 0
    var buildContextReads = 0
    var cancelledChecks = 0
    val requests = mutableListOf<Request>()
    val scheduledExecutors = mutableListOf<StubScheduledExecutorService>()
    val userMessages = mutableListOf<String>()

    // Every log of every target: message, properties and throwable messages.
    val loggedText = mutableListOf<String>()

    // When set, the wall clock moves by this step before elapsed-time read number stepAtElapsedRead; read 1 is at
    // verification.
    var stepAfterVerification: Long? = null
    var stepAtElapsedRead = 2
    var elapsedReads = 0
    var signedAt: Long? = null
    var minimumNotBefore: Long? = null
    var flagSelectionTags: List<String>? = null
    var flagSelectionIgnored: String? = null
    var listSelectionIgnored = true
    var responseKind = "valid"
    var credentialName = CanonicalResponseSigner.DEFAULT_CREDENTIAL
    var observeFullEvaluationData = false
    var endpoint = "https://flags.example.test/assignments?dd_env=test"
    var beforeResponse: () -> Unit = {}

    // When true, context callbacks wait in callbackQueue until the test runs them.
    var holdCallbacks = false
    val callbackQueue = ArrayDeque<Runnable>()
    lateinit var testedClient: FlagsClient

    @BeforeEach
    fun `set up`(forge: Forge) {
        val forgedContext = forge.getForgery<DatadogContext>()
        stubCore = createStubSdkCore(forge)
        fakeDatadogContext = forgedContext.copy(
            source = "android",
            featuresContext = emptyMap(),
            site = DatadogSite.STAGING
        )
        stubCore.stubDataStore(Feature.FLAGS_FEATURE_NAME, store)
        stubCore.stubNetworkResponses { request ->
            requests.add(request)
            beforeResponse()
            response(request)
        }
    }

    @AfterEach
    fun `tear down`() { stubCore.stopFeatures() }

    // region Steps and assertions

    fun setContext(subject: String = "subject", callback: EvaluationContextCallback? = null) =
        testedClient.setEvaluationContext(EvaluationContext(subject), callback)

    /** Sets the context and runs its fetch. */
    fun fetch(subject: String = "subject", callback: EvaluationContextCallback? = null) {
        setContext(subject, callback)
        queue.removeFirst().run()
    }

    /** Builds the client, then runs one fetch for "subject". */
    fun fetched(mode: ResponseSigningMode?, expireVerifiedFlags: Boolean = false, expireAfterMs: Long? = null) {
        create(mode, expireVerifiedFlags = expireVerifiedFlags, expireAfterMs = expireAfterMs)
        fetch()
    }

    fun critical(defaultValue: Boolean = false) = testedClient.resolveBooleanValue("critical-demo", defaultValue)

    fun state(): FlagsClientState = testedClient.state.getCurrentState()

    fun recordStates(): MutableList<FlagsClientState> = mutableListOf<FlagsClientState>().also { states ->
        testedClient.state.addListener(object : FlagsStateListener {
            override fun onStateChanged(newState: FlagsClientState) {
                states += newState
            }
        })
    }

    fun failureCallback(failures: MutableList<Throwable>) = object : EvaluationContextCallback {
        override fun onSuccess() = Unit
        override fun onFailure(error: Throwable) {
            failures += error
        }
    }

    /** Asserts that the client is in Error, and returns the error. */
    fun assertError(): Throwable? {
        val state = state()
        assertThat(state).isInstanceOf(FlagsClientState.Error::class.java)
        return (state as FlagsClientState.Error).error
    }

    fun assertSigningFailure(error: Throwable?, reason: ResponseSigningFailureReason) {
        assertThat(error).isInstanceOf(FlagsResponseSigningException::class.java)
        assertThat((error as FlagsResponseSigningException).reason).isEqualTo(reason)
    }

    fun assertExpiredState(expireVerifiedFlags: Boolean) {
        if (expireVerifiedFlags) {
            assertSigningFailure(assertError(), ResponseSigningFailureReason.EXPIRED_PROOF)
        } else {
            assertThat(state()).isEqualTo(FlagsClientState.Stale)
        }
    }

    fun signingEvents(): List<Map<String, Any?>> = stubCore.telemetryEventsWritten()
        .filter { it.message.startsWith("flags.response_signing ") }
        .map { it.additionalProperties }

    fun updateApp(applicationId: String, sessionId: String = "session") {
        val context = mapOf(FeatureContextKeys.RUM_CONTEXT to RumContext(applicationId, sessionId))
        fakeDatadogContext = fakeDatadogContext.copy(featuresContext = mapOf(Feature.RUM_FEATURE_NAME to context))
        stubCore.updateFeatureContext(Feature.RUM_FEATURE_NAME, false) { it.putAll(context) }
    }

    fun stopRum() {
        fakeDatadogContext = fakeDatadogContext.copy(featuresContext = emptyMap())
        stubCore.updateFeatureContext(Feature.RUM_FEATURE_NAME, false) { it.clear() }
    }

    fun advanceClock(seconds: Long) {
        now += seconds
        scheduledExecutors.toList().forEach { it.runDueTasks() }
    }

    /** Runs [block] with an OpenFeature probe on the test client, then shuts OpenFeature down. */
    suspend fun TestScope.withOpenFeature(block: suspend (OpenFeatureProbe) -> Unit) {
        val probe = OpenFeatureProbe(this, testedClient)
        try {
            block(probe)
        } finally {
            OpenFeatureAPI.shutdown()
        }
    }

    // endregion

    // region Client and response

    /** [mode] null builds a client that never calls `experimentalResponseSigning()`; [roots] null uses the pinned anchor. */
    fun create(
        mode: ResponseSigningMode?,
        roots: List<String>? = listOf(CanonicalResponseSigner.root),
        expireVerifiedFlags: Boolean = false,
        name: String? = null,
        buildFloor: Long = 0L,
        expireAfterMs: Long? = null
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
                    loggedText += logged(messageBuilder, throwable, additionalProperties)
                    stubCore.internalLogger
                        .log(level, target, messageBuilder, throwable, onlyOnce, additionalProperties)
                }

                override fun log(
                    level: InternalLogger.Level,
                    targets: List<InternalLogger.Target>,
                    messageBuilder: () -> String,
                    throwable: Throwable?,
                    onlyOnce: Boolean,
                    additionalProperties: Map<String, Any?>?
                ) {
                    if (InternalLogger.Target.USER in targets) userMessages += messageBuilder()
                    loggedText += logged(messageBuilder, throwable, additionalProperties)
                    stubCore.internalLogger
                        .log(level, targets, messageBuilder, throwable, onlyOnce, additionalProperties)
                }
            }
            override fun createScheduledExecutorService(executorContext: String): ScheduledExecutorService =
                StubScheduledExecutorService(executorContext) { (now + elapsedShift) * 1000 }
                    .also { scheduledExecutors += it }
            override fun getDatadogContext(withFeatureContexts: Set<String>) = fakeDatadogContext.also {
                if (withFeatureContexts.isEmpty()) coreContextReads++
            }
            override fun setContextUpdateReceiver(listener: FeatureContextUpdateReceiver) {
                stubCore.setContextUpdateReceiver(listener)
                fakeDatadogContext.featuresContext[Feature.RUM_FEATURE_NAME]?.let {
                    listener.onContextUpdate(Feature.RUM_FEATURE_NAME, it)
                }
            }
            override val timeProvider = object : TimeProvider by stubCore.timeProvider {
                override fun getDeviceTimestampMillis() = now * 1000
                override fun getDeviceElapsedRealtimeMillis(): Long {
                    elapsedReads++
                    stepAfterVerification?.takeIf { elapsedReads == stepAtElapsedRead }?.let { step ->
                        stepAfterVerification = null
                        now += step
                        elapsedShift -= step
                    }
                    return (now + elapsedShift) * 1000
                }
            }
            override fun createSingleThreadExecutorService(executorContext: String): ExecutorService {
                val executor = StubExecutorService(executorContext)
                return when {
                    executorContext == "flags-network" -> object : ExecutorService by executor {
                        override fun execute(command: Runnable) { queue.add(command) }
                    }
                    executorContext == "flags-callbacks" && holdCallbacks -> object : ExecutorService by executor {
                        override fun execute(command: Runnable) { callbackQueue.add(command) }
                    }
                    else -> executor
                }
            }
            override fun createOkHttpCallFactory(block: OkHttpClient.Builder.() -> Unit): Call.Factory {
                val factory = stubCore.createOkHttpCallFactory(block)
                return Call.Factory { request ->
                    val call = factory.newCall(request)
                    object : Call by call {
                        override fun isCanceled() = responseKind == "cancelled" && ++cancelledChecks > 1
                    }
                }
            }
        }
        val builder = FlagsConfiguration.Builder().trackExposures(false).trackEvaluations(false)
            .rumIntegrationEnabled(false).useCustomFlagEndpoint(endpoint)
        flagSelectionTags?.let { builder.flagSelection(it, null) }
        expireAfterMs?.let { builder.expireAfter(it) }
        when {
            mode == null -> Unit
            roots == null -> builder.experimentalResponseSigning(mode).expireVerifiedFlags(expireVerifiedFlags)
            else -> builder.responseSigningWithTestRoots(mode, roots, expireVerifiedFlags, buildFloor)
        }
        Flags.enable(builder.build(), core)
        val readsBeforeBuild = coreContextReads
        testedClient =
            (if (name == null) FlagsClient.Builder(sdkCore = core) else FlagsClient.Builder(name, core)).build()
        buildContextReads = coreContextReads - readsBeforeBuild
    }

    private fun logged(messageBuilder: () -> String, throwable: Throwable?, properties: Map<String, Any?>?): String =
        listOfNotNull(messageBuilder(), properties?.toString(), throwable?.toString(), throwable?.cause?.toString())
            .joinToString(" ")

    private fun response(request: Request): Response {
        val json = """
            {"data":{"attributes":{"observeFullEvaluationData":$observeFullEvaluationData,"flags":{"critical-demo":{
              "variationType":"boolean","variationValue":"true","doLog":false,
              "allocationKey":"test","variationKey":"on","reason":"TARGETING_MATCH","extraLogging":{}
            }}}}}
        """.trimIndent()
        val headers = CanonicalResponseSigner.response(
            request,
            json,
            credentialName,
            issuedAt = signedAt ?: CanonicalResponseSigner.now,
            minimumNotBefore = minimumNotBefore,
            flagSelectionIgnored = flagSelectionIgnored,
            listSelectionIgnored = listSelectionIgnored
        ).headers
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test")
            .code(if (responseKind == "403") 403 else 200)
            .headers(if (responseKind.startsWith("unsigned")) Headers.Builder().build() else headers)
            .body(
                when (responseKind) {
                    "tampered" -> (json + " ").toResponseBody()
                    "emitted-token-invalid" -> "{".toResponseBody()
                    "unsigned-false" -> json.replace("\"true\"", "\"false\"").toResponseBody()
                    else -> json.toResponseBody()
                }
            )
        if (responseKind.startsWith("emitted-token")) {
            response.request(request.newBuilder().header("dd-client-token", "different-emitted-token").build())
        }
        if (responseKind == "redirect") {
            response.priorResponse(
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(302).message("redirect").build()
            )
        }
        return response.build()
    }

    // endregion

    internal class RecordingStore(
        private val delegate: DataStoreHandler = StubDataStoreHandler()
    ) : DataStoreHandler by delegate {
        val values = mutableMapOf<String, String>()
        val writtenScopes = mutableListOf<String>()
        var operations = 0
        var removals = 0
        override fun <T : Any> setValue(
            key: String,
            data: T,
            version: Int,
            callback: DataStoreWriteCallback?,
            serializer: Serializer<T>
        ) {
            operations++
            serializer.serialize(data)?.let { json ->
                values[key] = json
                JsonParser.parseString(json).asJsonObject["responseSigningCacheScope"]?.let {
                    writtenScopes.add(it.asString)
                }
            }
            delegate.setValue(key, data, version, callback, serializer)
        }
        override fun <T : Any> value(
            key: String,
            version: Int?,
            callback: DataStoreReadCallback<T>,
            deserializer: Deserializer<String, T>
        ) {
            operations++
            delegate.value(key, version, callback, deserializer)
        }

        // A removal deletes stale targeting data; it is not a read or write of flag data.
        override fun removeValue(key: String, callback: DataStoreWriteCallback?) {
            removals++
            values.remove(key)
            delegate.removeValue(key, callback)
        }
    }

    /** Collects OpenFeature error statuses and provider error events, and drives the provider with one dispatcher. */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal class OpenFeatureProbe(private val scope: TestScope, private val client: FlagsClient) {
        val dispatcher = UnconfinedTestDispatcher(scope.testScheduler)
        val errorStatuses = mutableListOf<OpenFeatureStatus.Error>()
        val errorEvents = mutableListOf<OpenFeatureProviderEvents.ProviderError>()

        init {
            scope.backgroundScope.launch(dispatcher) {
                OpenFeatureAPI.statusFlow.filterIsInstance<OpenFeatureStatus.Error>().collect { errorStatuses += it }
            }
            scope.backgroundScope.launch(dispatcher) {
                OpenFeatureAPI.observe<OpenFeatureProviderEvents.ProviderError>().collect { errorEvents += it }
            }
        }

        fun initialize(): Job = scope.launch(dispatcher) {
            OpenFeatureAPI.setProviderAndWait(client.asOpenFeatureProvider(), ImmutableContext("subject"), dispatcher)
        }

        fun setContext(targetingKey: String): Job = scope.launch(dispatcher) {
            OpenFeatureAPI.setEvaluationContextAndWait(ImmutableContext(targetingKey))
        }
    }

    companion object {
        const val PREFIX = "x-datadog-feature-flags-"
        const val PROOF_WINDOW_SECONDS = 300L
        const val TEN_MINUTES_MS = 600_000L
        const val THIRTY_DAYS_SECONDS = 30L * 24 * 60 * 60
        const val HOUR_SECONDS = 3600L

        // The SDK release floor (ResponseSigningVerifier.BUILD_FLOOR, internal); the shared fixture leaves expire before it.
        const val RELEASE_BUILD_FLOOR = 1795564800L
        const val INITIALIZATION_TIMEOUT_SECONDS = 5L
        const val CLOCK_STEP_ALLOWANCE_SECONDS = 30L
    }
}

/** A test step that runs on the harness: a clock change, a fetch or a context change. */
internal typealias Step = ResponseSigningClientTestBase.() -> Unit

/** One flags response for a new client: the response kind, and the expected read value and request count. */
internal data class FetchCase(
    val label: String,
    val mode: ResponseSigningMode,
    val kind: String,
    val value: Boolean,
    val requests: Int = 1,
    val code: String? = null,
    val endpoint: String? = null,
    val cancelledChecks: Int? = null,
    val stopDuringFetch: Boolean = false
) {
    override fun toString() = label
}

/** A read after one verified fetch, after [action] changes the clock or the client. */
internal data class ReadCase(
    val label: String,
    val mode: ResponseSigningMode,
    val expireVerifiedFlags: Boolean,
    val expireAfterMs: Long?,
    val value: Boolean,
    val state: Class<out FlagsClientState>?,
    val action: Step
) {
    override fun toString() = label
}

/** A RUM context change after one verified fetch; [refresh] runs a second fetch that sends the new ID. */
internal data class RumCase(
    val label: String,
    val initialApplicationId: String?,
    val refresh: Boolean,
    val refreshedApplicationId: String?,
    val change: Step
) {
    override fun toString() = label
}
