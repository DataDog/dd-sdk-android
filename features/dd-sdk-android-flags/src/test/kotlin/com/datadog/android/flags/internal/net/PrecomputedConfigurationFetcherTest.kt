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
import com.datadog.android.flags.internal.model.FlagKeyObfuscation
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Trigger
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.DependencyEvaluation
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.EvaluationError
import com.datadog.android.flags.internal.serialization.PortableFlagsConfigurationCodec
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.utils.verifyLog
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class PrecomputedConfigurationFetcherTest {

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockFlagsFeatureScope: FeatureScope

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockAssignmentsReader: PrecomputedAssignmentsReader

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @StringForgery
    lateinit var fakeTargetingKey: String

    @LongForgery(min = 1L, max = 4_102_444_800_000L)
    var fakeNow: Long = 0L

    private val fakeBody = response()

    private lateinit var testedFetcher: PrecomputedConfigurationFetcher

    @BeforeEach
    fun `set up`() {
        fakeDatadogContext = fakeDatadogContext.copy(source = "android")
        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeNow
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn mockFlagsFeatureScope
        whenever(mockSdkCore.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))) doReturn fakeDatadogContext

        testedFetcher = createFetcher()
    }

    // region success

    @Test
    fun `M return the precomputed entry W fetch() { successful response }`(
        @StringForgery fakeEtag: String,
        @StringForgery fakeIgnoredReason: String
    ) {
        // Given
        val context = context("plan" to "\"premium\"")
        val requestContext = requestContext("plan" to "premium")
        whenever(
            mockAssignmentsReader.readPrecomputedFlags(
                eq(requestContext),
                eq(fakeDatadogContext),
                any(),
                isNull(),
                any()
            )
        ) doReturn PrecomputedAssignmentsResponse(fakeBody, fakeIgnoredReason, fakeEtag)

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success

        // Then
        val configuration = result.configuration
        assertThat(configuration.response).isEqualTo(fakeBody)
        assertThat(configuration.context).isEqualTo(context)
        assertThat(configuration.fetchedAt).isEqualTo(fakeNow.toDouble())
        assertThat(configuration.etag).isEqualTo(fakeEtag)
        assertThat(configuration.assignments.flags.keys).containsExactly(FLAG_KEY)
        assertThat(configuration.assignments.flags[FLAG_KEY]?.variationValue).isEqualTo("on")
        assertThat(configuration.assignments.obfuscation).isNull()
        assertThat(configuration.flagErrors).isEmpty()
        assertThat(configuration.evaluationErrors).isEmpty()
        assertThat(result.flagSelectionIgnoredReason).isEqualTo(fakeIgnoredReason)
        // As for FlagsClient and the rules fetch, an ignored selection is reported.
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            "flagSelection was ignored by the server ($fakeIgnoredReason). Loaded the full flag configuration."
        )
    }

    @Test
    fun `M keep a null etag W fetch() { response without ETag }`() {
        // Given
        whenever(
            mockAssignmentsReader.readPrecomputedFlags(
                any(),
                eq(fakeDatadogContext),
                any(),
                anyOrNull(),
                any()
            )
        ) doReturn
            PrecomputedAssignmentsResponse(fakeBody, null)

        // When
        val result = testedFetcher.fetch(context()) as PrecomputedConfigurationFetchResult.Success

        // Then
        assertThat(result.configuration.etag).isNull()
        assertThat(result.flagSelectionIgnoredReason).isNull()
    }

    @Test
    fun `M fail only the malformed flag, like a decoded string W fetch() { malformed flag and error record }`(
        @StringForgery fakeEtag: String
    ) {
        // Given
        val errorRecord = JsonParser.parseString(
            """{"reason":"ERROR","errorCode":"GENERAL","errorMessage":"failed",""" +
                """"dependencyEvaluations":[{"flagKey":"$FLAG_KEY","isPresentInAssignment":true}]}"""
        )
        val errors = JsonObject().apply { add("failed", errorRecord) }
        val body = response(
            flags = mapOf(FLAG_KEY to flag(), "malformed" to JsonObject().apply { addProperty("doLog", true) }),
            attributes = JsonObject().apply { add("flagEvaluationErrors", errors) }
        )
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(body, null, fakeEtag)
        val codec = PortableFlagsConfigurationCodec()

        // When
        val result = testedFetcher.fetch(context("age" to "30")) as PrecomputedConfigurationFetchResult.Success
        val fetched = result.configuration
        val saved = codec.encode(PortableFlagsConfiguration(precomputed = fetched))
        val decoded = checkNotNull(codec.decode(saved).precomputed)

        // Then
        assertThat(fetched.assignments.flags.keys).containsExactly(FLAG_KEY)
        assertThat(fetched.flagErrors).containsOnlyKeys("malformed")
        val dependency = DependencyEvaluation.Success(FLAG_KEY, isPresentInAssignment = true)
        assertThat(fetched.evaluationErrors).isEqualTo(
            mapOf("failed" to EvaluationError("GENERAL", "failed", listOf(dependency)))
        )
        assertThat(decoded.flagErrors).isEqualTo(fetched.flagErrors)
        assertThat(decoded.evaluationErrors).isEqualTo(fetched.evaluationErrors)
        assertThat(decoded.assignments).usingRecursiveComparison().isEqualTo(fetched.assignments)
        assertThat(decoded.response).isEqualTo(fetched.response)
        assertThat(decoded.context).isEqualTo(fetched.context)
        assertThat(decoded.fetchedAt).isEqualTo(fetched.fetchedAt)
        assertThat(decoded.etag).isEqualTo(fetched.etag)
    }

    @Test
    fun `M send initialization then context change diagnostics W fetch() { two fetches }`() {
        // Given
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(fakeBody, null)

        // When
        testedFetcher.fetch(context())
        testedFetcher.fetch(context())

        // Then
        argumentCaptor<Diagnostics> {
            verify(mockAssignmentsReader, times(2))
                .readPrecomputedFlags(eq(requestContext()), eq(fakeDatadogContext), capture(), isNull(), any())
            assertThat(firstValue.fetch.sequence).isEqualTo(1L)
            assertThat(firstValue.fetch.trigger).isEqualTo(Trigger.INITIALIZATION)
            assertThat(secondValue.fetch.sequence).isEqualTo(2L)
            assertThat(secondValue.fetch.trigger).isEqualTo(Trigger.CONTEXT_CHANGE)
            assertThat(secondValue.sdk.instanceId).isEqualTo(firstValue.sdk.instanceId)
        }
    }

    @Test
    fun `M keep typed values in the configuration W fetch() { typed attributes }`() {
        // Given
        val context = context(
            "age" to "30",
            "premium" to "true",
            "score" to "1.5",
            "tags" to "[\"a\",\"b\"]",
            "address" to "{\"city\":\"Paris\"}",
            "missing" to "null"
        )
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(fakeBody, null)

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success

        // Then
        val savedContext = checkNotNull(result.configuration.context)
        assertThat(savedContext).isEqualTo(context)
        assertThat(savedContext.get("age").asJsonPrimitive.isNumber).isTrue()
        argumentCaptor<EvaluationContext> {
            verify(mockAssignmentsReader).readPrecomputedFlags(
                capture(),
                eq(fakeDatadogContext),
                any(),
                isNull(),
                any()
            )
            assertThat(firstValue.targetingKey).isEqualTo(fakeTargetingKey)
            // The context of the token and opt-out checks; the request sends the typed values.
            assertThat(firstValue.attributes).isEqualTo(
                mapOf(
                    "age" to "30",
                    "premium" to "true",
                    "score" to "1.5",
                    "tags" to "[\"a\",\"b\"]",
                    "address" to "{\"city\":\"Paris\"}",
                    "missing" to "null"
                )
            )
        }
    }

    @Test
    fun `M send numbers as the Double that the server reads W fetch() { typed numbers }`() {
        // Given
        val context = context("nested" to "{\"ratio\":2.50,\"items\":[1e21,0.1]}").apply {
            addProperty("age", 30.0)
            addProperty("large", 1.5e21)
            addProperty("small", 1e-7)
            addProperty("long", 9_007_199_254_740_993L)
        }
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(fakeBody, null)

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success

        // Then
        assertThat(result.configuration.context?.get("age")?.asDouble).isEqualTo(30.0)
        assertThat(result.configuration.context?.get("long")?.asLong).isEqualTo(9_007_199_254_740_993L)
        argumentCaptor<Map<String, Any?>> {
            verify(mockAssignmentsReader).readPrecomputedFlags(
                any(),
                eq(fakeDatadogContext),
                any(),
                isNull(),
                capture()
            )
            // The endpoint takes no nested value, so an object is sent as its JSON text. The targeting key is sent as
            // `targeting_key` only.
            assertThat(firstValue).isEqualTo(
                mapOf(
                    "nested" to "{\"ratio\":2.50,\"items\":[1e21,0.1]}",
                    "age" to JsonPrimitive(30.0),
                    "large" to JsonPrimitive(1.5e21),
                    "small" to JsonPrimitive(1e-7),
                    "long" to JsonPrimitive(9_007_199_254_740_992.0)
                )
            )
        }
    }

    @Test
    fun `M keep the configuration apart from the caller W fetch() { caller changes the context afterwards }`() {
        // Given
        val context = context("plan" to "\"premium\"")
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(fakeBody, null)

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success
        context.addProperty("plan", "free")

        // Then
        assertThat(result.configuration.context?.get("plan")?.asString).isEqualTo("premium")
    }

    @Test
    fun `M save the targeting key that was sent W fetch() { caller changes the targeting key during the request }`() {
        // Given
        val context = context("plan" to "\"premium\"")
        whenever(
            mockAssignmentsReader.readPrecomputedFlags(
                eq(requestContext("plan" to "premium")),
                any(),
                any(),
                isNull(),
                any()
            )
        ) doAnswer {
            context.addProperty("targetingKey", "changed-$fakeTargetingKey")
            PrecomputedAssignmentsResponse(fakeBody, null)
        }

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success

        // Then
        assertThat(result.configuration.context).isEqualTo(context("plan" to "\"premium\""))
    }

    @Test
    fun `M save the attributes that were sent W fetch() { caller changes attributes during the request }`() {
        // Given
        val context = context("plan" to "\"premium\"", "account" to "{\"tier\":\"gold\"}")
        whenever(
            mockAssignmentsReader.readPrecomputedFlags(
                eq(requestContext("plan" to "premium", "account" to "{\"tier\":\"gold\"}")),
                any(),
                any(),
                isNull(),
                any()
            )
        ) doAnswer {
            context.addProperty("plan", "free")
            context.getAsJsonObject("account").addProperty("tier", "basic")
            PrecomputedAssignmentsResponse(fakeBody, null)
        }

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success

        // Then
        assertThat(result.configuration.context)
            .isEqualTo(context("plan" to "\"premium\"", "account" to "{\"tier\":\"gold\"}"))
    }

    @Test
    fun `M send an empty targeting key W fetch() { context without a targeting key }`() {
        // Given
        val context = JsonObject().apply { addProperty("plan", "premium") }
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(fakeBody, null)

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success

        // Then
        assertThat(result.configuration.context).isEqualTo(context)
        verify(mockAssignmentsReader).readPrecomputedFlags(
            eq(EvaluationContext("", mapOf("plan" to "premium"))),
            eq(fakeDatadogContext),
            any(),
            isNull(),
            any()
        )
    }

    @Test
    fun `M keep the token out of the configuration W fetch() { assignment token }`(
        @StringForgery(regex = "[a-zA-Z0-9]{16,32}") fakeToken: String
    ) {
        // Given
        val context = context("plan" to "\"premium\"", AssignmentAuthorization.ATTRIBUTE to "\"$fakeToken\"")
        val targetingContext = requestContext("plan" to "premium")
        whenever(
            mockAssignmentsReader.readPrecomputedFlags(
                eq(targetingContext),
                eq(fakeDatadogContext),
                any(),
                eq(fakeToken),
                any()
            )
        ) doReturn PrecomputedAssignmentsResponse(fakeBody, null)

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success

        // Then
        assertThat(result.configuration.context).isEqualTo(context("plan" to "\"premium\""))
        assertThat(result.configuration.context?.has(AssignmentAuthorization.ATTRIBUTE)).isFalse()
    }

    @ParameterizedTest
    @ValueSource(strings = ["42", "true", "{}", "[\"token\"]"])
    fun `M send no token and warn W fetch() { token that is not a string }`(token: String) {
        // Given
        val context = context("plan" to "\"premium\"", AssignmentAuthorization.ATTRIBUTE to token)
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(fakeBody, null)

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success

        // Then
        assertThat(result.configuration.context?.has(AssignmentAuthorization.ATTRIBUTE)).isFalse()
        verify(mockAssignmentsReader).readPrecomputedFlags(
            eq(requestContext("plan" to "premium")),
            eq(fakeDatadogContext),
            any(),
            isNull(),
            any()
        )
        verify(mockAssignmentsReader, never()).readPrecomputedFlags(any(), any(), any(), any(), any())
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            AssignmentAuthorization.INVALID_TOKEN_MESSAGE,
            onlyOnce = true
        )
    }

    @Test
    fun `M send no token and not warn W fetch() { null token }`() {
        // Given
        val context = context("plan" to "\"premium\"", AssignmentAuthorization.ATTRIBUTE to "null")
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(fakeBody, null)

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success

        // Then
        assertThat(result.configuration.context?.has(AssignmentAuthorization.ATTRIBUTE)).isFalse()
        verify(mockAssignmentsReader, never()).readPrecomputedFlags(any(), any(), any(), any(), any())
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M accept the configuration W fetch() { acknowledged opt-out }`() {
        // Given
        testedFetcher = createFetcher(ExperimentationOptOutMode.IMMEDIATE)
        val context = context(ExperimentationOptOut.ATTRIBUTE to "\"2026-01-01T00:00:00Z\"")
        val requestContext = requestContext(ExperimentationOptOut.ATTRIBUTE to "2026-01-01T00:00:00Z")
        val body = response(attributes = evaluationOptions("""{"experimentation_opt_out":true}"""))
        whenever(
            mockAssignmentsReader.readPrecomputedFlags(
                eq(requestContext),
                eq(fakeDatadogContext),
                any(),
                isNull(),
                any()
            )
        ) doReturn PrecomputedAssignmentsResponse(body, null)

        // When
        val result = testedFetcher.fetch(context) as PrecomputedConfigurationFetchResult.Success

        // Then
        assertThat(result.configuration.response).isEqualTo(body)
        assertThat(result.configuration.context).isEqualTo(context)
    }

    @Test
    fun `M accept obfuscated assignments W fetch() { native Android source }`() {
        // Given
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(obfuscatedResponse(), null)

        // When
        val result = testedFetcher.fetch(context()) as PrecomputedConfigurationFetchResult.Success

        // Then
        assertThat(result.configuration.assignments.obfuscation).isEqualTo(FlagKeyObfuscation.fromSalt(FAKE_SALT))
        assertThat(result.configuration.assignments.flags.keys).containsExactly(HASHED_KEY)
    }

    // endregion

    // region failures

    @ParameterizedTest
    @ValueSource(strings = ["42", "true", "null", "{}", "[\"key\"]"])
    fun `M return INVALID_CONTEXT without a request W fetch() { targeting key that is not a string }`(key: String) {
        // Given
        val context = JsonObject().apply { add("targetingKey", JsonParser.parseString(key)) }

        // When
        val result = testedFetcher.fetch(context)

        // Then
        assertThat(result).isEqualTo(failure(PrecomputedConfigurationFetchResult.Reason.INVALID_CONTEXT))
        verifyNoInteractions(mockAssignmentsReader)
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["\"not-a-timestamp\"", "\"\"", "42", "true", "null", "{}", "[\"2026-01-01T00:00:00Z\"]"]
    )
    fun `M return INVALID_CONTEXT without a request W fetch() { malformed opt-out attribute }`(value: String) {
        // Given
        testedFetcher = createFetcher(ExperimentationOptOutMode.IMMEDIATE)

        // When
        val result = testedFetcher.fetch(context(ExperimentationOptOut.ATTRIBUTE to value))

        // Then
        assertThat(result).isEqualTo(failure(PrecomputedConfigurationFetchResult.Reason.INVALID_CONTEXT))
        verifyNoInteractions(mockAssignmentsReader)
    }

    @Test
    fun `M return UNAVAILABLE without a request W fetch() { Flags feature not registered }`() {
        // Given
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn null

        // When
        val result = testedFetcher.fetch(context())

        // Then
        assertThat(result).isEqualTo(failure(PrecomputedConfigurationFetchResult.Reason.UNAVAILABLE))
        verifyNoInteractions(mockAssignmentsReader)
    }

    @Test
    fun `M return UNAVAILABLE without a request W fetch() { no SDK context }`() {
        // Given
        whenever(mockSdkCore.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))) doReturn null

        // When
        val result = testedFetcher.fetch(context())

        // Then
        assertThat(result).isEqualTo(failure(PrecomputedConfigurationFetchResult.Reason.UNAVAILABLE))
        verifyNoInteractions(mockAssignmentsReader)
    }

    @Test
    fun `M return NETWORK_ERROR W fetch() { request fails }`() {
        // Given
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn null

        // When
        val result = testedFetcher.fetch(context())

        // Then
        assertThat(result).isEqualTo(failure(PrecomputedConfigurationFetchResult.Reason.NETWORK_ERROR))
    }

    @Test
    fun `M return NETWORK_ERROR with the server's message W fetch() { status not OK }`() {
        // Given
        val message = "Failed to fetch flag configuration: Environment not found"
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResult.Rejected(message)

        // When
        val result = testedFetcher.fetch(context())

        // Then
        assertThat(result).isEqualTo(
            PrecomputedConfigurationFetchResult.Failure(
                PrecomputedConfigurationFetchResult.Reason.NETWORK_ERROR,
                message
            )
        )
    }

    @Test
    fun `M return AUTHORIZATION_REJECTED W fetch() { server rejects the token }`(
        @StringForgery(regex = "[a-zA-Z0-9]{16,32}") fakeToken: String
    ) {
        // Given
        val context = context(AssignmentAuthorization.ATTRIBUTE to "\"$fakeToken\"")
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), eq(fakeToken), any())) doReturn
            PrecomputedAssignmentsResult.AuthorizationRejected

        // When
        val result = testedFetcher.fetch(context)

        // Then
        assertThat(result).isEqualTo(failure(PrecomputedConfigurationFetchResult.Reason.AUTHORIZATION_REJECTED))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "not JSON", "{}", "{\"data\":{\"attributes\":{\"flags\":{}}}}",
            "{\"data\":{\"attributes\":{\"createdAt\":\"2026-01-01T00:00:00Z\",\"flags\":[]}}}"
        ]
    )
    fun `M return INVALID_RESPONSE W fetch() { body that is not a precomputed response }`(body: String) {
        // Given
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(body, null)

        // When
        val result = testedFetcher.fetch(context())

        // Then
        assertThat(result).isEqualTo(failure(PrecomputedConfigurationFetchResult.Reason.INVALID_RESPONSE))
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["{}", "{\"experimentation_opt_out\":false}", "{\"experimentation_opt_out_mode\":\"disabled\"}"]
    )
    fun `M return INVALID_RESPONSE and warn W fetch() { opt-out not acknowledged }`(options: String) {
        // Given
        testedFetcher = createFetcher(ExperimentationOptOutMode.IMMEDIATE)
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(response(attributes = evaluationOptions(options)), null)

        // When
        val result = testedFetcher.fetch(context(ExperimentationOptOut.ATTRIBUTE to "\"2026-01-01T00:00:00Z\""))

        // Then
        assertThat(result).isEqualTo(failure(PrecomputedConfigurationFetchResult.Reason.INVALID_RESPONSE))
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            "The response does not match the requested experimentation opt-out policy."
        )
    }

    @Test
    fun `M return INVALID_RESPONSE W fetch() { opt-out acknowledged without an opt-out request }`() {
        // Given
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(
                response(attributes = evaluationOptions("""{"experimentation_opt_out":true}""")),
                null
            )

        // When
        val result = testedFetcher.fetch(context())

        // Then
        assertThat(result).isEqualTo(failure(PrecomputedConfigurationFetchResult.Reason.INVALID_RESPONSE))
    }

    @Test
    fun `M return INVALID_RESPONSE W fetch() { obfuscated assignments for a cross-platform source }`(
        @StringForgery(regex = "react-native|flutter") fakeSource: String
    ) {
        // Given
        whenever(mockSdkCore.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))) doReturn
            fakeDatadogContext.copy(source = fakeSource)
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), any(), anyOrNull(), any())) doReturn
            PrecomputedAssignmentsResponse(obfuscatedResponse(), null)

        // When
        val result = testedFetcher.fetch(context())

        // Then
        assertThat(result).isEqualTo(failure(PrecomputedConfigurationFetchResult.Reason.INVALID_RESPONSE))
    }

    // endregion

    private fun createFetcher(mode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED) =
        PrecomputedConfigurationFetcher(
            sdkCore = mockSdkCore,
            assignmentsReader = mockAssignmentsReader,
            experimentationOptOutMode = mode
        )

    /** The request context for [context]: like the browser, `targetingKey` is also an attribute. */
    private fun requestContext(vararg attributes: Pair<String, String>) =
        EvaluationContext(fakeTargetingKey, attributes.toMap())

    /** The fake targeting key, then [attributes] with their JSON values. */
    private fun context(vararg attributes: Pair<String, String>) = JsonObject().apply {
        addProperty("targetingKey", fakeTargetingKey)
        attributes.forEach { (key, json) -> add(key, JsonParser.parseString(json)) }
    }

    private fun flag() = JsonObject().apply {
        addProperty("allocationKey", "allocation")
        addProperty("variationKey", "variant-on")
        addProperty("variationType", "string")
        addProperty("variationValue", "on")
        addProperty("reason", "TARGETING_MATCH")
        addProperty("doLog", true)
    }

    private fun evaluationOptions(options: String) = JsonObject().apply {
        add("evaluation_options", JsonParser.parseString(options))
    }

    private fun response(
        flags: Map<String, JsonObject> = mapOf(FLAG_KEY to flag()),
        attributes: JsonObject = JsonObject()
    ): String = JsonObject().apply {
        add(
            "data",
            JsonObject().apply {
                add(
                    "attributes",
                    attributes.deepCopy().apply {
                        addProperty("createdAt", "2026-01-01T00:00:00Z")
                        add("flags", JsonObject().apply { flags.forEach { (key, flag) -> add(key, flag) } })
                    }
                )
            }
        )
    }.toString()

    private fun obfuscatedResponse() = response(
        flags = mapOf(HASHED_KEY to flag()),
        attributes = JsonObject().apply {
            addProperty("obfuscated", true)
            add(
                "obfuscation",
                JsonObject().apply {
                    addProperty("scheme", FlagKeyObfuscation.SCHEME)
                    addProperty("salt", FAKE_SALT)
                }
            )
        }
    )

    private fun failure(reason: PrecomputedConfigurationFetchResult.Reason) =
        PrecomputedConfigurationFetchResult.Failure(reason)

    private companion object {
        const val FLAG_KEY = "flag"
        const val FAKE_SALT = "000102030405060708090a0b0c0d0e0f"
        const val HASHED_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    }
}
