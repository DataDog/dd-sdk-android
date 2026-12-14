/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.net

import com.datadog.android.DatadogSite
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.flags.internal.rules.RulesEvaluationContext
import com.datadog.android.flags.internal.rules.RulesReason
import com.datadog.android.flags.internal.selection.FlagSelection
import com.datadog.android.flags.internal.serialization.PortableFlagsConfigurationCodec
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.utils.verifyLog
import com.datadog.android.utils.withRumContext
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.Call
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.IOException
import java.util.Base64
import java.util.stream.Stream

/**
 * The browser's `fetchRulesConfiguration` tests, and its "rules-based GET" flag selection tests, ported, with the
 * cases of the iOS port. The request goes through the real request factory and downloader, to a fake transport.
 */
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class RulesConfigurationFetcherTest {

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockFlagsFeatureScope: FeatureScope

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    /** The requests of every fetch of the test, in order. */
    private val requests = mutableListOf<Request>()

    @BeforeEach
    fun `set up`() {
        fakeDatadogContext = fakeDatadogContext.copy(
            site = DatadogSite.US1,
            clientToken = "test-token",
            service = "",
            env = "test",
            source = "android",
            sdkVersion = "3.6.0",
            featuresContext = emptyMap()
        )
        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn FAKE_NOW
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn mockFlagsFeatureScope
        whenever(mockSdkCore.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))) doAnswer { fakeDatadogContext }
    }

    // region Request and response

    @Test
    fun `M decode the response and send the browser's request W fetch()`() {
        // Given: a clock that moves on while the request is in flight.
        val fetcher = fetcher(headers = mapOf("ETag" to "\"v1\"")) {
            whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn FAKE_NOW + 60_000L
        }

        // When
        val result = fetcher.fetch() as RulesConfigurationFetchResult.Success

        // Then: the codec's rules entry, with `fetchedAt` taken before the request, as in the browser.
        val configuration = result.configuration
        val rules = checkNotNull(configuration.rules)
        assertThat(rules.configuration.environmentName).isEqualTo("prod")
        assertThat(rules.configuration.flags.keys).containsExactly("test-flag")
        assertThat(rules.response).isEqualTo(Base64.getEncoder().encodeToString(BROWSER_RULES))
        assertThat(rules.fetchedAt).isEqualTo(FAKE_NOW.toDouble())
        assertThat(rules.etag).isEqualTo("\"v1\"")
        assertThat(configuration.precomputed).isNull()
        assertThat(configuration.configurationError).isNull()
        assertThat(configuration.precomputedError).isNull()
        assertThat(configuration.rulesError).isNull()

        assertThat(requests).hasSize(1)
        val request = requests.single()
        assertThat(request.method).isEqualTo("GET")
        assertThat(request.body).isNull()
        assertThat(request.url.toString()).isEqualTo("$RULES_URL?dd_env=test")
        assertThat(request.headers.toMultimap()).isEqualTo(
            mapOf(
                "accept" to listOf("application/protobuf"),
                "dd-client-library-language" to listOf("dd-sdk-android"),
                "dd-client-library-version" to listOf("3.6.0"),
                "dd-client-token" to listOf("test-token")
            )
        )
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M send the source of a bridge SDK W fetch()`() {
        // Given
        fakeDatadogContext = fakeDatadogContext.copy(source = "react-native", sdkVersion = "2.0.0")

        // When
        fetcher().fetch()

        // Then: the values of the precomputed body's `source`, as the browser sends its `sourcePayload` in both places.
        val request = requests.single()
        assertThat(request.header("DD-Client-Library-Language")).isEqualTo("react-native")
        assertThat(request.header("DD-Client-Library-Version")).isEqualTo("2.0.0")
    }

    @Test
    fun `M send the application ID and the service as the precomputed request does W fetch()`(
        @Forgery fakeRumContext: RumContext
    ) {
        // Given
        fakeDatadogContext = fakeDatadogContext.copy(service = "checkout-android").withRumContext(fakeRumContext)

        // When
        fetcher().fetch()

        // Then
        val request = requests.single()
        assertThat(request.header("dd-application-id")).isEqualTo(fakeRumContext.applicationId)
        assertThat(request.header("dd-service")).isEqualTo("checkout-android")
    }

    @ParameterizedTest
    @MethodSource("rulesHosts")
    fun `M use the rules host of each site W fetch()`(site: DatadogSite, host: String) {
        // Given
        fakeDatadogContext = fakeDatadogContext.copy(site = site)

        // When
        fetcher().fetch()

        // Then
        assertThat(requests.single().url.toString())
            .isEqualTo("https://$host/api/v2/feature-flagging/config/rules-based/client?dd_env=test")
    }

    @ParameterizedTest
    @CsvSource(
        "US1_FED,",
        "US1,not a url"
    )
    fun `M fail with no request W fetch() { no rules URL }`(site: DatadogSite, customEndpoint: String?) {
        // Given: the government sites have no flags CDN, as in the browser.
        fakeDatadogContext = fakeDatadogContext.copy(site = site)

        // When
        val result = fetcher(customEndpoint = customEndpoint).fetch()

        // Then
        assertThat(result).isEqualTo(networkError())
        assertThat(requests).isEmpty()
    }

    @ParameterizedTest
    @MethodSource("datadogEnvironments")
    fun `M set dd_env as URLSearchParams does W fetch()`(env: String, customEndpoint: String?, expectedUrl: String) {
        // Given
        fakeDatadogContext = fakeDatadogContext.copy(env = env)

        // When
        fetcher(customEndpoint = customEndpoint).fetch()

        // Then: `url.searchParams.set('dd_env', env)` writes a space as `+`, and percent-encodes every byte but
        // letters, digits and `*-._`. It replaces the first parameter whose decoded name is `dd_env`, and removes
        // the others.
        assertThat(requests.single().url.toString()).isEqualTo(expectedUrl)
    }

    @Test
    fun `M send the rules request to the custom flag endpoint W fetch()`() {
        // When
        val result = fetcher(customEndpoint = "https://proxy.example.com/rules").fetch()

        // Then: as the browser's `flaggingProxy`, the custom endpoint replaces the rules URL.
        assertThat(result).isInstanceOf(RulesConfigurationFetchResult.Success::class.java)
        val request = requests.single()
        assertThat(request.url.toString()).isEqualTo("https://proxy.example.com/rules?dd_env=test")
        assertThat(request.header("Accept")).isEqualTo("application/protobuf")
    }

    @ParameterizedTest
    @MethodSource("errorResponses")
    fun `M fail with the browser's message W fetch() { status is not OK }`(
        status: Int,
        contentType: String?,
        statusText: String,
        body: String,
        detail: String
    ) {
        // Given
        val fetcher = fetcher(
            status = status,
            statusText = statusText,
            headers = contentType?.let { mapOf("Content-Type" to it) }.orEmpty(),
            body = body.toByteArray()
        )

        // When
        val result = fetcher.fetch()

        // Then
        assertThat(result).isEqualTo(
            RulesConfigurationFetchResult.Failure(
                RulesConfigurationFetchResult.Reason.NETWORK_ERROR,
                "Failed to fetch flag configuration: $detail"
            )
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            "Failed to download the rules-based configuration: $status"
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @Test
    fun `M fail with the browser's message W fetch() { status is not OK, body decodes }`() {
        // When
        val result = fetcher(status = 304, statusText = "Not Modified").fetch()

        // Then
        assertThat(result).isEqualTo(
            RulesConfigurationFetchResult.Failure(
                RulesConfigurationFetchResult.Reason.NETWORK_ERROR,
                "Failed to fetch flag configuration: Not Modified"
            )
        )
    }

    @Test
    fun `M fail W fetch() { body does not decode }`() {
        // Given: a field with fewer bytes than its length. The browser's `configurationFromRulesBinary` throws for it.
        val fetcher = fetcher(body = byteArrayOf(0x0A, 0x04))

        // When
        val result = fetcher.fetch()

        // Then
        assertThat(result).isEqualTo(
            RulesConfigurationFetchResult.Failure(RulesConfigurationFetchResult.Reason.INVALID_RESPONSE)
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.TELEMETRY,
            "Failed to decode the rules-based configuration response"
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @Test
    fun `M return a configuration without flags W fetch() { empty body }`() {
        // When
        val result = fetcher(body = ByteArray(0)).fetch() as RulesConfigurationFetchResult.Success

        // Then: as in the browser, an empty body is the protobuf of an empty configuration.
        assertThat(result.configuration.rules?.configuration?.flags).isEmpty()
    }

    @ParameterizedTest
    @MethodSource("absentEtags")
    fun `M keep a null etag W fetch() { ETag absent or empty }`(headers: Map<String, String>) {
        // When
        val result = fetcher(headers = headers).fetch() as RulesConfigurationFetchResult.Success

        // Then
        assertThat(checkNotNull(result.configuration.rules).etag).isNull()
    }

    @Test
    fun `M fail W fetch() { transport error }`() {
        // Given
        val fakeError = IOException("offline")
        val fetcher = RulesConfigurationFetcher(
            mockSdkCore,
            downloader(
                Call.Factory { request ->
                    requests.add(request)
                    mock<Call>().apply { whenever(execute()).thenThrow(fakeError) }
                }
            )
        )

        // When
        val result = fetcher.fetch()

        // Then
        assertThat(result).isEqualTo(networkError())
        assertThat(requests).hasSize(1)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            "Unexpected error while downloading flags",
            throwable = fakeError
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @Test
    fun `M fail with no request W fetch() { Flags is not enabled }`() {
        // Given
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn null

        // When
        val result = fetcher().fetch(FlagSelection(tags = listOf("t".repeat(201)), keyPatterns = null))

        // Then: as the precomputed fetch, the selection is not read without a request.
        assertThat(result).isEqualTo(
            RulesConfigurationFetchResult.Failure(RulesConfigurationFetchResult.Reason.UNAVAILABLE)
        )
        assertThat(requests).isEmpty()
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M return a configuration that round trips through a string and evaluates W fetch()`() {
        // Given
        val codec = PortableFlagsConfigurationCodec()
        val fetched = (fetcher(headers = mapOf("ETag" to "v1")).fetch() as RulesConfigurationFetchResult.Success)
            .configuration

        // When
        val loaded = codec.decode(codec.encode(fetched))

        // Then: the string keeps the entry, and the loaded entry evaluates on the device with no other request.
        val rules = checkNotNull(loaded.rules)
        assertThat(loaded.configurationError).isNull()
        assertThat(loaded.rulesError).isNull()
        assertThat(rules.response).isEqualTo(fetched.rules?.response)
        assertThat(rules.fetchedAt).isEqualTo(FAKE_NOW.toDouble())
        assertThat(rules.etag).isEqualTo("v1")
        mapOf("US" to RulesReason.TARGETING_MATCH, "FR" to RulesReason.SPLIT).forEach { (country, reason) ->
            val evaluation = rules.evaluator.evaluate(
                flagKey = "test-flag",
                defaultValue = false,
                context = RulesEvaluationContext.create("user-1", mapOf("country" to country)),
                evaluationTimeMs = FAKE_NOW
            )
            assertThat(evaluation.value).isTrue()
            assertThat(evaluation.variant).isEqualTo("on")
            assertThat(evaluation.reason).isEqualTo(reason)
            assertThat(evaluation.errorCode).isNull()
        }
        assertThat(requests).hasSize(1)
    }

    // endregion

    // region Flag selection (the browser's "rules-based GET" cases)

    @Test
    fun `M append repeated selection parameters to the query W fetch()`() {
        // When
        fetcher().fetch(FlagSelection(tags = listOf("team:web", "beta"), keyPatterns = listOf("checkout", "ffe-*")))

        // Then: in canonical order, after `dd_env`.
        assertThat(requests.single().url.toString()).isEqualTo(
            "$RULES_URL?dd_env=test&selected_flag_tags=beta&selected_flag_tags=team%3Aweb" +
                "&selected_flag_key_patterns=checkout&selected_flag_key_patterns=ffe-%2A"
        )
        verifyNoInteractions(mockInternalLogger)
    }

    @ParameterizedTest
    @MethodSource("encodedSelectionValues")
    fun `M percent-encode selection values as the browser does W fetch()`(value: String, encoded: String) {
        // When
        fetcher().fetch(FlagSelection(tags = null, keyPatterns = listOf(value)))

        // Then
        assertThat(requests.single().url.toString())
            .isEqualTo("$RULES_URL?dd_env=test&selected_flag_key_patterns=$encoded")
    }

    @ParameterizedTest
    @MethodSource("emptySelections")
    fun `M leave the request unchanged W fetch() { no selection }`(selection: FlagSelection?) {
        // When
        fetcher().fetch(selection)

        // Then
        assertThat(requests.single().url.toString()).isEqualTo("$RULES_URL?dd_env=test")
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M drop an over-limit selection and load the full configuration W fetch()`() {
        // When
        val result = fetcher().fetch(FlagSelection(tags = listOf("t".repeat(201)), keyPatterns = null))

        // Then
        assertThat(result).isInstanceOf(RulesConfigurationFetchResult.Success::class.java)
        assertThat(requests.single().url.toString()).isEqualTo("$RULES_URL?dd_env=test")
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            "flagSelection was not sent (invalid_tag: each tag is at most 200 UTF-8 bytes). " +
                "Loading the full flag configuration."
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.TELEMETRY,
            "Flag selection dropped",
            onlyOnce = true,
            additionalProperties = mapOf("reason" to "invalid_tag")
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @Test
    fun `M send one request without the selection W fetch() { URL would exceed 8192 bytes }`() {
        // Given
        val keyPatterns = (0 until 31).map { "$it".padEnd(200, '*') }

        // When
        val result = fetcher().fetch(FlagSelection(tags = null, keyPatterns = keyPatterns))

        // Then
        assertThat(result).isInstanceOf(RulesConfigurationFetchResult.Success::class.java)
        assertThat(requests.single().url.toString()).isEqualTo("$RULES_URL?dd_env=test")
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            "flagSelection was not sent (too_many_values: the request URL is at most 8192 bytes). " +
                "Loading the full flag configuration."
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.TELEMETRY,
            "Flag selection dropped",
            onlyOnce = true,
            additionalProperties = mapOf("reason" to "too_many_values")
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @Test
    fun `M send the selection W fetch() { URL is exactly 8192 bytes }`() {
        // Given: the browser's computation of a selection that makes the URL exactly 8,192 bytes long.
        val keyPatterns = (0 until 31).map { "$it".padEnd(200, 'k') }
        val patternsLength = keyPatterns.sumOf { "&selected_flag_key_patterns=".length + it.length }
        val tagRoom = MAX_RULES_URL_BYTES - "$RULES_URL?dd_env=test".length - patternsLength
        val tagCount = (tagRoom + 199) / 200
        val tagValueBytes = tagRoom - tagCount * "&selected_flag_tags=".length
        val tags = (0 until tagCount).map { index ->
            "$index".padEnd(tagValueBytes / tagCount + if (index < tagValueBytes % tagCount) 1 else 0, 't')
        }

        // When
        fetcher().fetch(FlagSelection(tags = tags, keyPatterns = keyPatterns))

        // Then
        assertThat(requests.single().url.toString()).hasSize(MAX_RULES_URL_BYTES)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M report a selection ignored by the server and keep the full configuration W fetch()`() {
        // When
        val result = fetcher(headers = mapOf("DD-Flag-Selection-Ignored" to "too_many_values"))
            .fetch(FlagSelection(tags = listOf("beta"), keyPatterns = null))

        // Then
        assertThat(result).isInstanceOf(RulesConfigurationFetchResult.Success::class.java)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            "flagSelection was ignored by the server (too_many_values). Loaded the full flag configuration."
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.TELEMETRY,
            "Flag selection ignored",
            onlyOnce = true,
            additionalProperties = mapOf("reason" to "too_many_values")
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @Test
    fun `M report an ignored reason that the server does not send as unknown W fetch()`() {
        // When: a proxy behind a custom endpoint controls this header, so its value must not reach logs or telemetry.
        fetcher(headers = mapOf("DD-Flag-Selection-Ignored" to "token=secret"))
            .fetch(FlagSelection(tags = listOf("beta"), keyPatterns = null))

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            "flagSelection was ignored by the server (unknown). Loaded the full flag configuration."
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.TELEMETRY,
            "Flag selection ignored",
            onlyOnce = true,
            additionalProperties = mapOf("reason" to "unknown")
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @Test
    fun `M not report an ignored selection W fetch() { body does not decode }`() {
        // When: as for FlagsClient, an ignored selection is reported only once the configuration is accepted.
        val result = fetcher(
            headers = mapOf("DD-Flag-Selection-Ignored" to "too_many_values"),
            body = byteArrayOf(0x0A, 0x04)
        ).fetch(FlagSelection(tags = listOf("beta"), keyPatterns = null))

        // Then
        assertThat(result).isEqualTo(
            RulesConfigurationFetchResult.Failure(RulesConfigurationFetchResult.Reason.INVALID_RESPONSE)
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.TELEMETRY,
            "Failed to decode the rules-based configuration response"
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @Test
    fun `M not read the ignored header W fetch() { no selection sent }`() {
        // Given
        val fetcher = fetcher(headers = mapOf("DD-Flag-Selection-Ignored" to "too_many_values"))
        val tooLong = (0 until 31).map { "$it".padEnd(200, '*') }

        // When: no selection, and a selection that is dropped because the URL would be too long.
        fetcher.fetch()
        fetcher.fetch(FlagSelection(tags = null, keyPatterns = tooLong))

        // Then: only the dropped selection is reported.
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            "flagSelection was not sent (too_many_values: the request URL is at most 8192 bytes). " +
                "Loading the full flag configuration."
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.TELEMETRY,
            "Flag selection dropped",
            onlyOnce = true,
            additionalProperties = mapOf("reason" to "too_many_values")
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @Test
    fun `M report a dropped selection on every call W fetch()`() {
        // Given
        val fetcher = fetcher()
        val selection = FlagSelection(tags = listOf("t".repeat(201)), keyPatterns = null)

        // When
        fetcher.fetch(selection)
        fetcher.fetch(selection)

        // Then: both calls log. The telemetry is marked onlyOnce, so the logger sends it once per process. With
        // times(2), the matcher form checks both messages, where the string form checks only that one matches.
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            {
                it == "flagSelection was not sent (invalid_tag: each tag is at most 200 UTF-8 bytes). " +
                    "Loading the full flag configuration."
            },
            mode = times(2)
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.TELEMETRY,
            { it == "Flag selection dropped" },
            onlyOnce = true,
            mode = times(2),
            additionalProperties = mapOf("reason" to "invalid_tag")
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    // endregion

    // region Helpers

    private fun fetcher(
        status: Int = HTTP_OK,
        statusText: String = "OK",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray = BROWSER_RULES,
        customEndpoint: String? = null,
        onRequest: () -> Unit = {}
    ): RulesConfigurationFetcher {
        val callFactory = Call.Factory { request ->
            requests.add(request)
            onRequest()
            val response = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message(statusText)
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .body(body.toResponseBody())
                .build()
            mock<Call>().apply { whenever(execute()) doReturn response }
        }
        return RulesConfigurationFetcher(mockSdkCore, downloader(callFactory, customEndpoint))
    }

    private fun downloader(callFactory: Call.Factory, customEndpoint: String? = null) =
        PrecomputedAssignmentsDownloader(
            callFactory,
            mockInternalLogger,
            PrecomputedAssignmentsRequestFactory(mockInternalLogger, customEndpoint, flagSelection = null)
        )

    private fun networkError() =
        RulesConfigurationFetchResult.Failure(RulesConfigurationFetchResult.Reason.NETWORK_ERROR)

    // endregion

    companion object {
        private const val FAKE_NOW = 1_700_000_000_250L
        private const val HTTP_OK = 200
        private const val RULES_URL =
            "https://ufc-client.ff-cdn.datadoghq.com/api/v2/feature-flagging/config/rules-based/client"

        /**
         * The rules response of the browser's `rules-v1-wire.json` test data: the environment "prod", and one boolean
         * flag, `test-flag`. It serves "on" to every subject, with the reason TARGETING_MATCH where `country` is
         * "US", and SPLIT elsewhere. It is fetched from openfeature-js-client at the commit pinned in
         * `ci/feature-flags-precomputed-fixtures.json`.
         */
        private val BROWSER_RULES: ByteArray = checkNotNull(
            RulesConfigurationFetcherTest::class.java.classLoader
                ?.getResourceAsStream("browser-rules/browser-rules.binpb")
        ).use { it.readBytes() }

        private const val JSON_API_ERROR = """{"errors":[{"status":"404","detail":"Environment not found"}]}"""

        @JvmStatic
        fun rulesHosts(): Stream<Arguments> = Stream.of(
            Arguments.of(DatadogSite.US1, "ufc-client.ff-cdn.datadoghq.com"),
            Arguments.of(DatadogSite.US3, "ufc-client.ff-cdn.us3.datadoghq.com"),
            Arguments.of(DatadogSite.US5, "ufc-client.ff-cdn.us5.datadoghq.com"),
            Arguments.of(DatadogSite.EU1, "ufc-client.ff-cdn.datadoghq.eu"),
            Arguments.of(DatadogSite.AP1, "ufc-client.ff-cdn.ap1.datadoghq.com"),
            Arguments.of(DatadogSite.AP2, "ufc-client.ff-cdn.ap2.datadoghq.com"),
            Arguments.of(DatadogSite.UK1, "ufc-client.ff-cdn.uk1.datadoghq.com"),
            Arguments.of(DatadogSite.STAGING, "ufc-client.ff-cdn.datad0g.com")
        )

        @JvmStatic
        fun datadogEnvironments(): Stream<Arguments> = Stream.of(
            Arguments.of("", null, "$RULES_URL?dd_env="),
            Arguments.of("my env/\u00E9*~-._", null, "$RULES_URL?dd_env=my+env%2F%C3%A9*%7E-._"),
            Arguments.of("test", "https://proxy.example.com/rules", "https://proxy.example.com/rules?dd_env=test"),
            Arguments.of(
                "test",
                "https://proxy.example.com/rules?a=1&dd_env=old&dd_env=other&b=2",
                "https://proxy.example.com/rules?a=1&dd_env=test&b=2"
            ),
            // `URLSearchParams` compares decoded names, so `%64d_env` and `dd%5Fenv` are `dd_env` parameters.
            Arguments.of(
                "test",
                "https://proxy.example.com/rules?%64d_env=old&keep=a%2Fb&dd%5Fenv=other",
                "https://proxy.example.com/rules?dd_env=test&keep=a%2Fb"
            ),
            Arguments.of(
                "test",
                "https://proxy.example.com/rules?&&a=1&%64d_env&dd+env=b",
                "https://proxy.example.com/rules?a=1&dd_env=test&dd+env=b"
            )
        )

        @JvmStatic
        fun errorResponses(): Stream<Arguments> = Stream.of(
            // The `detail` of the first JSON:API error, for both JSON types.
            Arguments.of(404, "application/json", "Not Found", JSON_API_ERROR, "Environment not found"),
            Arguments.of(
                403,
                "application/vnd.api+json",
                "Forbidden",
                """{"errors":[{"detail":"No access"},{"detail":"Other"}]}""",
                "No access"
            ),
            // A JSON body without `errors`, or without a string `detail`, or that is not JSON.
            Arguments.of(500, "application/json", "Server Error", """{"message":"Internal"}""", "Unknown error"),
            Arguments.of(500, "application/json", "Server Error", """{"errors":[{"detail":42}]}""", "Unknown error"),
            Arguments.of(500, "application/json", "Server Error", """{"errors":[]}""", "Unknown error"),
            Arguments.of(502, "application/json", "Bad Gateway", "<html>", "Unknown error"),
            // Another type: the status text, which HTTP/2 does not have.
            Arguments.of(500, "text/plain", "Internal Server Error", "Internal", "Internal Server Error"),
            Arguments.of(503, null, "", "", "Unknown error"),
            // The browser compares the whole header value, so a parameter makes it another type.
            Arguments.of(404, "application/json; charset=utf-8", "Not Found", JSON_API_ERROR, "Not Found")
        )

        @JvmStatic
        fun encodedSelectionValues(): Stream<Arguments> = Stream.of(
            Arguments.of("ffe-*", "ffe-%2A"),
            Arguments.of("a b", "a%20b"),
            Arguments.of("(x)!", "%28x%29%21"),
            Arguments.of("it's", "it%27s"),
            Arguments.of("~a-b_c.d", "~a-b_c.d"),
            Arguments.of("\u00E9", "%C3%A9")
        )

        @JvmStatic
        fun absentEtags(): Stream<Arguments> = Stream.of(
            Arguments.of(emptyMap<String, String>()),
            Arguments.of(mapOf("ETag" to ""))
        )

        @JvmStatic
        fun emptySelections(): Stream<Arguments> = Stream.of(
            Arguments.of(null),
            Arguments.of(FlagSelection(tags = emptyList(), keyPatterns = null)),
            Arguments.of(FlagSelection(tags = listOf(" "), keyPatterns = listOf("")))
        )
    }
}
