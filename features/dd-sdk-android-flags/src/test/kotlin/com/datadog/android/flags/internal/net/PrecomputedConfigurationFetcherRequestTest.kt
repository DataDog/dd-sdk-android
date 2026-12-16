/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.time.TimeProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

/**
 * Checks the request body of the fetch through the real request factory and downloader, against the body that the
 * browser's `fetchPrecomputedConfiguration` sends for the same context.
 */
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class PrecomputedConfigurationFetcherRequestTest {

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockFlagsFeatureScope: FeatureScope

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockCallFactory: Call.Factory

    @Mock
    lateinit var mockCall: Call

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @StringForgery(regex = "[a-z0-9-]{8,16}")
    lateinit var fakeTargetingKey: String

    @BeforeEach
    fun `set up`() {
        fakeDatadogContext = fakeDatadogContext.copy(source = "android")
        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn FAKE_NOW
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn mockFlagsFeatureScope
        whenever(mockSdkCore.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))) doReturn fakeDatadogContext
        whenever(mockCallFactory.newCall(any())) doReturn mockCall
        whenever(mockCall.execute()) doReturn response(JsonObject())
    }

    @Test
    fun `M send typed attribute values W fetch() { typed context }`() {
        // Given
        val context = JsonParser.parseString(
            """{"targetingKey":"$fakeTargetingKey","plan":"pro","age":30.0,"ratio":2.50,"premium":true,""" +
                """"tags":["a",1.0],"address":{"city":"Paris"},"missing":null,"dd_assignment_token":"token-1"}"""
        ).asJsonObject.apply { addProperty("large", 9_007_199_254_740_993L) }

        // When
        val result = fetcher(ExperimentationOptOutMode.DISABLED).fetch(context)

        // Then
        assertThat(result).isInstanceOf(PrecomputedConfigurationFetchResult.Success::class.java)
        val request = sentRequest()
        val subject = body(request).getAsJsonObject("data").getAsJsonObject("attributes").getAsJsonObject("subject")
        assertThat(subject.get("targeting_key").asString).isEqualTo(fakeTargetingKey)
        // The endpoint takes a string, a boolean, a number or null, and converts it for each condition. It takes no
        // nested value, so an object or an array is sent as its JSON text. A number is the Double that the server
        // reads. The targeting key is sent as `targeting_key` only, and the assignment token as a header.
        val attributes = subject.getAsJsonObject("targeting_attributes")
        assertThat(attributes.keySet()).containsExactlyInAnyOrder(
            "plan",
            "age",
            "ratio",
            "premium",
            "tags",
            "address",
            "missing",
            "large"
        )
        assertThat(attributes.get("plan").asString).isEqualTo("pro")
        assertThat(attributes.get("age").asJsonPrimitive.isNumber).isTrue()
        assertThat(attributes.get("age").asDouble).isEqualTo(30.0)
        assertThat(attributes.get("ratio").asDouble).isEqualTo(2.5)
        assertThat(attributes.get("premium").asJsonPrimitive.isBoolean).isTrue()
        assertThat(attributes.get("premium").asBoolean).isTrue()
        assertThat(attributes.get("tags").asString).isEqualTo("""["a",1.0]""")
        assertThat(attributes.get("address").asString).isEqualTo("""{"city":"Paris"}""")
        assertThat(attributes.get("missing").isJsonNull).isTrue()
        assertThat(attributes.get("large").asDouble).isEqualTo(9_007_199_254_740_992.0)
        assertThat(request.header(AssignmentAuthorization.HEADER)).isEqualTo("token-1")
    }

    @Test
    fun `M return INVALID_CONTEXT with no request W fetch() { context with a number that is not finite }`() {
        // A number that is not finite has no JSON form, and a saved NaN never matches its own context.
        listOf(
            context().apply { addProperty("score", Double.NaN) },
            context().apply { addProperty("score", Double.POSITIVE_INFINITY) },
            context().apply { add("nested", JsonParser.parseString("""{"items":[1]}""")) }.apply {
                getAsJsonObject("nested").getAsJsonArray("items").add(Double.NEGATIVE_INFINITY)
            }
        ).forEach { context ->
            // When
            val result = fetcher(ExperimentationOptOutMode.DISABLED).fetch(context)

            // Then
            assertThat(result).isInstanceOf(PrecomputedConfigurationFetchResult.Failure::class.java)
            assertThat((result as PrecomputedConfigurationFetchResult.Failure).reason)
                .isEqualTo(PrecomputedConfigurationFetchResult.Reason.INVALID_CONTEXT)
        }
        verify(mockCallFactory, never()).newCall(any())
    }

    @Test
    fun `M send the request without a token W fetch() { assignment token that is not finite }`() {
        // Given
        // The token is neither a targeting attribute nor saved, and its own check drops a token that is not a string.
        val context = context().apply { addProperty(AssignmentAuthorization.ATTRIBUTE, Double.NaN) }

        // When
        val result = fetcher(ExperimentationOptOutMode.DISABLED).fetch(context)

        // Then
        assertThat(result).isInstanceOf(PrecomputedConfigurationFetchResult.Success::class.java)
        val request = sentRequest()
        assertThat(request.header(AssignmentAuthorization.HEADER)).isNull()
        val subject = body(request).getAsJsonObject("data").getAsJsonObject("attributes").getAsJsonObject("subject")
        assertThat(subject.getAsJsonObject("targeting_attributes").keySet())
            .doesNotContain(AssignmentAuthorization.ATTRIBUTE)
    }

    @ParameterizedTest
    @CsvSource("IMMEDIATE, immediate", "FUTURE_EXPERIMENTS_ONLY, future_experiments_only")
    fun `M send the opt-out mode W fetch() { opted-out context }`(
        mode: ExperimentationOptOutMode,
        wireMode: String
    ) {
        // Given
        val context = context().apply { addProperty(ExperimentationOptOut.ATTRIBUTE, CUTOFF) }
        whenever(mockCall.execute()) doReturn response(acknowledgement(wireMode))

        // When
        val result = fetcher(mode).fetch(context)

        // Then
        assertThat(result).isInstanceOf(PrecomputedConfigurationFetchResult.Success::class.java)
        val attributes = body(sentRequest()).getAsJsonObject("data").getAsJsonObject("attributes")
        assertThat(attributes.get("evaluation_options"))
            .isEqualTo(JsonParser.parseString("""{"experimentation_opt_out_mode":"$wireMode"}"""))
        assertThat(attributes.getAsJsonObject("subject").getAsJsonObject("targeting_attributes").get(OPT_OUT).asString)
            .isEqualTo(CUTOFF)
    }

    @ParameterizedTest
    @EnumSource(ExperimentationOptOutMode::class)
    fun `M send no opt-out mode W fetch() { context without an opt-out timestamp }`(mode: ExperimentationOptOutMode) {
        // When
        fetcher(mode).fetch(context())

        // Then
        assertThat(body(sentRequest()).getAsJsonObject("data").getAsJsonObject("attributes").has("evaluation_options"))
            .isFalse()
    }

    @Test
    fun `M send the timestamp as an attribute only W fetch() { disabled mode, invalid timestamp }`() {
        // Given
        val context = context().apply { addProperty(ExperimentationOptOut.ATTRIBUTE, 42) }

        // When
        val result = fetcher(ExperimentationOptOutMode.DISABLED).fetch(context)

        // Then
        // Like the browser, a disabled opt-out does not read the member, so it is an ordinary attribute.
        assertThat(result).isInstanceOf(PrecomputedConfigurationFetchResult.Success::class.java)
        val attributes = body(sentRequest()).getAsJsonObject("data").getAsJsonObject("attributes")
        assertThat(attributes.has("evaluation_options")).isFalse()
        assertThat(attributes.getAsJsonObject("subject").getAsJsonObject("targeting_attributes").get(OPT_OUT).asDouble)
            .isEqualTo(42.0)
    }

    private fun fetcher(mode: ExperimentationOptOutMode): PrecomputedConfigurationFetcher {
        val requestFactory = PrecomputedAssignmentsRequestFactory(
            internalLogger = mockInternalLogger,
            customFlagEndpoint = ENDPOINT,
            flagSelection = null,
            experimentationOptOutMode = mode
        )
        val downloader = PrecomputedAssignmentsDownloader(mockCallFactory, mockInternalLogger, requestFactory)
        return PrecomputedConfigurationFetcher(mockSdkCore, downloader, mode)
    }

    private fun context() = JsonObject().apply { addProperty("targetingKey", fakeTargetingKey) }

    private fun sentRequest(): Request = argumentCaptor<Request> {
        verify(mockCallFactory).newCall(capture())
    }.firstValue

    private fun body(request: Request): JsonObject {
        val buffer = Buffer()
        checkNotNull(request.body).writeTo(buffer)
        return JsonParser.parseString(buffer.readUtf8()).asJsonObject
    }

    private fun acknowledgement(wireMode: String) = JsonObject().apply {
        addProperty("experimentation_opt_out", true)
        addProperty("experimentation_opt_out_mode", wireMode)
        addProperty(OPT_OUT, CUTOFF)
    }

    private fun response(evaluationOptions: JsonObject): Response {
        val body = JsonObject().apply {
            add(
                "data",
                JsonObject().apply {
                    add(
                        "attributes",
                        JsonObject().apply {
                            addProperty("createdAt", "2026-01-01T00:00:00Z")
                            add("evaluation_options", evaluationOptions)
                            add("flags", JsonObject())
                        }
                    )
                }
            )
        }
        return Response.Builder()
            .request(Request.Builder().url(ENDPOINT).build())
            .protocol(Protocol.HTTP_1_1)
            .code(HTTP_OK)
            .message("OK")
            .body(body.toString().toResponseBody("application/vnd.api+json".toMediaType()))
            .build()
    }

    private companion object {
        const val ENDPOINT = "https://flags.example.com/precompute-assignments"
        const val OPT_OUT = ExperimentationOptOut.ATTRIBUTE
        const val CUTOFF = "2026-01-01T00:00:00Z"
        const val FAKE_NOW = 1_700_000_000_000L
        const val HTTP_OK = 200
    }
}
