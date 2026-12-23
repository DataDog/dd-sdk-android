/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.Feature.Companion.FLAGS_FEATURE_NAME
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.core.persistence.datastore.DataStoreContent
import com.datadog.android.flags.internal.DatadogFlagsClient
import com.datadog.android.flags.internal.FlagsFeature
import com.datadog.android.flags.internal.NoOpFlagsClient
import com.datadog.android.flags.internal.diagnostics.FlagsDebugEvent
import com.datadog.android.flags.internal.model.FlagsStateEntry
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.selection.CanonicalFlagSelection
import com.datadog.android.flags.internal.selection.FlagSelectionCanonicalizer
import com.datadog.android.flags.internal.selection.FlagSelectionError
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.Call
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.ExecutorService

@ExtendWith(MockitoExtension::class, ForgeExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class FlagsClientTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockFlagsClient: FlagsClient

    @Mock
    lateinit var mockSecondSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockSecondFlagsClient: FlagsClient

    @Mock
    lateinit var mockClientSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockClientFeatureScope: FeatureScope

    @Mock
    lateinit var mockClientDataStore: DataStoreHandler

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger).thenReturn(mockInternalLogger)
        whenever(mockSecondSdkCore.internalLogger).thenReturn(mockInternalLogger)
        whenever(mockSdkCore.name).thenReturn("test-sdk")
        whenever(mockSecondSdkCore.name).thenReturn("test-sdk-2")

        // Tracke Evaluations turned off to avoid verifying the EvaluationsFeature for now.
        val configuration = FlagsConfiguration.Builder().trackEvaluations(false).build()

        // Enable the Flags Feature for first SDK core
        Flags.enable(configuration, mockSdkCore)

        // Capture the registered feature and mock getFeature() to return a FeatureScope wrapping it
        argumentCaptor<Feature> {
            verify(mockSdkCore).registerFeature(capture())
            val capturedFeature = lastValue as FlagsFeature
            val mockFeatureScope = mock<FeatureScope>()
            whenever(
                mockFeatureScope.unwrap<FlagsFeature>()
            ).thenReturn(capturedFeature)
            whenever(mockSdkCore.getFeature(FLAGS_FEATURE_NAME))
                .thenReturn(mockFeatureScope)
        }

        // Enable the Flags Feature for second SDK core
        Flags.enable(configuration, mockSecondSdkCore)

        // Capture the second registered feature
        argumentCaptor<Feature> {
            verify(mockSecondSdkCore).registerFeature(capture())
            val capturedFeature = lastValue as FlagsFeature
            val mockFeatureScope = mock<FeatureScope>()
            whenever(
                mockFeatureScope.unwrap<FlagsFeature>()
            ).thenReturn(capturedFeature)
            whenever(mockSecondSdkCore.getFeature(FLAGS_FEATURE_NAME))
                .thenReturn(mockFeatureScope)
        }
    }

    @AfterEach
    fun `tear down`() {
        clearRegisteredClients(mockSdkCore)
        clearRegisteredClients(mockSecondSdkCore)
    }

    // Helper methods for test setup
    private fun registerClient(client: FlagsClient, sdkCore: FeatureSdkCore, name: String) {
        val flagsFeature = sdkCore.getFeature(FLAGS_FEATURE_NAME)
            ?.unwrap<FlagsFeature>()
        flagsFeature?.getOrRegisterNewClient(name) { client }
    }

    private fun unregisterClient(name: String, sdkCore: FeatureSdkCore) {
        val flagsFeature = sdkCore.getFeature(FLAGS_FEATURE_NAME)
            ?.unwrap<FlagsFeature>()
        flagsFeature?.unregisterClient(name)
    }

    private fun clearRegisteredClients(sdkCore: FeatureSdkCore) {
        val flagsFeature = sdkCore.getFeature(FLAGS_FEATURE_NAME)
            ?.unwrap<FlagsFeature>()
        flagsFeature?.clearClients()
    }

    @Test
    fun `M key persisted flags by the configured selection W createInternal() { flag selection }`(
        @StringForgery fakeFlagKey: String,
        @StringForgery fakeClientName: String
    ) {
        // Given
        val mockCore = mock<FeatureSdkCore>()
        val mockDataStore = mock<DataStoreHandler>()
        val mockFeatureScope = mock<FeatureScope>()
        whenever(mockCore.internalLogger).thenReturn(mockInternalLogger)
        whenever(mockCore.timeProvider).thenReturn(mock())
        whenever(mockCore.createSingleThreadExecutorService(any())).thenReturn(mock<ExecutorService>())
        whenever(mockCore.createOkHttpCallFactory(any())).thenReturn(mock<Call.Factory>())
        whenever(mockFeatureScope.dataStore).thenReturn(mockDataStore)
        whenever(mockCore.getFeature(FLAGS_FEATURE_NAME)).thenReturn(mockFeatureScope)
        lateinit var readCallback: DataStoreReadCallback<FlagsStateEntry>
        doAnswer {
            readCallback = it.getArgument(2)
            null
        }.whenever(mockDataStore).value<FlagsStateEntry>(any(), anyOrNull(), any(), any())
        val configuration = FlagsConfiguration.Builder()
            .trackEvaluations(false)
            .flagSelection(tags = listOf("mobile"), keyPatterns = null)
            .build()
        val client = FlagsClient.createInternal(
            configuration = configuration,
            featureSdkCore = mockCore,
            flagsFeature = FlagsFeature(mockCore, configuration),
            evaluationsFeature = null,
            name = fakeClientName,
            evaluationTelemetryOptOutParameterEnabled = false
        ) as DatadogFlagsClient

        // When
        readCallback.onSuccess(
            DataStoreContent(
                1,
                FlagsStateEntry(
                    evaluationContext = EvaluationContext("user"),
                    flags = mapOf(
                        fakeFlagKey to
                            PrecomputedFlag(
                                "boolean",
                                "true",
                                false,
                                "allocation",
                                "on",
                                JSONObject(),
                                "TARGETING_MATCH"
                            )
                    ),
                    lastUpdateTimestamp = 0L,
                    flagSelection = CanonicalFlagSelection(tags = listOf("mobile"), keyPatterns = emptyList())
                )
            )
        )

        // Then
        assertThat(client.getFlagAssignmentsSnapshot()).containsOnlyKeys(fakeFlagKey)
    }

    @Test
    fun `M write the requested and effective selection W createInternal() {flag selection}`(
        @StringForgery(regex = "[a-z]{1,32}") fakeTag: String,
        @StringForgery fakeClientName: String
    ) {
        // Given
        val configuration = FlagsConfiguration.Builder()
            .trackEvaluations(false)
            .flagSelection(tags = listOf(" $fakeTag ", fakeTag), keyPatterns = null)
            .build()

        // When
        createClient(configuration, fakeClientName)

        // Then
        val details = debugRecord(FlagsDebugEvent.CONFIGURATION_SELECTION).getJSONObject("details")
        assertThat(details.getJSONObject("requested").getJSONArray("tags").toString())
            .isEqualTo(JSONArray(listOf(" $fakeTag ", fakeTag)).toString())
        assertThat(details.getJSONObject("requested").isNull("keyPatterns")).isTrue()
        assertThat(details.getJSONObject("effective").getJSONArray("tags").toString())
            .isEqualTo(JSONArray(listOf(fakeTag)).toString())
        assertThat(details.getJSONObject("effective").getJSONArray("keyPatterns").length()).isZero()
        assertThat(details.isNull("error")).isTrue()
    }

    @Test
    fun `M write the drop reason W createInternal() {too many flag selection values}`(
        @StringForgery(regex = "[a-z]{1,32}") fakeTag: String,
        @StringForgery fakeClientName: String
    ) {
        // Given
        val fakeTags = (0..FlagSelectionCanonicalizer.MAX_VALUES).map { "$fakeTag$it" }
        val configuration = FlagsConfiguration.Builder()
            .trackEvaluations(false)
            .flagSelection(tags = fakeTags, keyPatterns = null)
            .build()

        // When
        createClient(configuration, fakeClientName)

        // Then
        val details = debugRecord(FlagsDebugEvent.CONFIGURATION_SELECTION).getJSONObject("details")
        assertThat(details.getJSONObject("requested").getJSONArray("tags").length()).isEqualTo(fakeTags.size)
        assertThat(details.isNull("effective")).isTrue()
        assertThat(details.getString("error")).isEqualTo(FlagSelectionError.TOO_MANY_VALUES.reason)
    }

    // region Static Flag Resolution Methods

    @Test
    fun `M return no-op default W get() + resolveBooleanValue() {no client registered for SDK core}`(
        @StringForgery fakeFlagKey: String,
        @BoolForgery fakeFlagDefaultValue: Boolean
    ) {
        // When
        val client = FlagsClient.get(sdkCore = mockSdkCore)
        val result = client.resolveBooleanValue(fakeFlagKey, fakeFlagDefaultValue)

        // Then
        assertThat(client).isInstanceOf(NoOpFlagsClient::class.java)
        assertThat(result).isEqualTo(fakeFlagDefaultValue)
    }

    @Test
    fun `M delegate to registered client W setEvaluationContext() {client registered for SDK core}`() {
        // Given
        val fakeContext = EvaluationContext("user123", mapOf("plan" to "premium"))
        registerClient(mockFlagsClient, mockSdkCore, "default")

        // When
        val client = FlagsClient.get(sdkCore = mockSdkCore)
        client.setEvaluationContext(fakeContext)

        // Then
        assertThat(client).isEqualTo(mockFlagsClient)
        verify(mockFlagsClient).setEvaluationContext(fakeContext)
    }

    // endregion

    // region Internal unregister/clear Methods

    @Test
    fun `M remove client W unregister() {client registered for SDK core}`() {
        // Given
        registerClient(mockFlagsClient, mockSdkCore, "default")

        // When
        unregisterClient("default", mockSdkCore)

        // Then
        // Verify client was removed by checking no-op behavior
        val client = FlagsClient.get(sdkCore = mockSdkCore)
        assertThat(client).isInstanceOf(NoOpFlagsClient::class.java)
        assertThat(client.resolveBooleanValue("test", false)).isFalse()
    }

    @Test
    fun `M do nothing W unregister() {no client registered for SDK core}`() {
        // When / Then - should not throw
        assertDoesNotThrow {
            unregisterClient("default", mockSdkCore)
        }

        // Verify operation completed without affecting other state
        val client = FlagsClient.get(sdkCore = mockSdkCore)
        assertThat(client).isInstanceOf(NoOpFlagsClient::class.java)
    }

    @Test
    fun `M only remove specific client W unregister() {multiple clients registered, other cores unaffected}`() {
        // Given
        registerClient(mockFlagsClient, mockSdkCore, "default")
        registerClient(mockSecondFlagsClient, mockSecondSdkCore, "default")

        // When
        unregisterClient("default", mockSdkCore)

        // Then
        // First should be no-op, second should still be registered
        val firstClient = FlagsClient.get(sdkCore = mockSdkCore)
        assertThat(firstClient).isInstanceOf(NoOpFlagsClient::class.java)
        assertThat(firstClient.resolveBooleanValue("test", false)).isFalse()

        // Second client should still be registered
        val secondClient = FlagsClient.get(sdkCore = mockSecondSdkCore)
        assertThat(secondClient).isEqualTo(mockSecondFlagsClient)
    }

    @Test
    fun `M remove all clients W clear() {multiple clients registered across SDK cores}`() {
        // Given
        registerClient(mockFlagsClient, mockSdkCore, "default")
        registerClient(mockSecondFlagsClient, mockSecondSdkCore, "default")

        // When
        clearRegisteredClients(mockSdkCore)
        clearRegisteredClients(mockSecondSdkCore)

        // Then
        // Both should now be no-op
        val firstClient = FlagsClient.get(sdkCore = mockSdkCore)
        val secondClient = FlagsClient.get(sdkCore = mockSecondSdkCore)
        assertThat(firstClient).isInstanceOf(NoOpFlagsClient::class.java)
        assertThat(secondClient).isInstanceOf(NoOpFlagsClient::class.java)
        assertThat(firstClient.resolveBooleanValue("test", false)).isFalse()
        assertThat(secondClient.resolveBooleanValue("test", false)).isFalse()
    }

    @Test
    fun `M do nothing W clear() {no clients registered across any SDK cores}`() {
        // When / Then - should not throw
        assertDoesNotThrow {
            clearRegisteredClients(mockSdkCore)
        }

        // Verify operation completed - should still return no-op clients
        val client = FlagsClient.get(sdkCore = mockSdkCore)
        assertThat(client).isInstanceOf(NoOpFlagsClient::class.java)
    }

    // endregion

    // region Builder API Tests

    @Test
    fun `M log warning W Builder#build() {client already exists}`() {
        // Given
        registerClient(mockFlagsClient, mockSdkCore, "default")

        // When
        val client = FlagsClient.Builder(sdkCore = mockSdkCore).build()

        // Then - should return existing client and log warning
        assertThat(client).isEqualTo(mockFlagsClient)
        argumentCaptor<() -> String> {
            verify(mockInternalLogger).log(
                eq(InternalLogger.Level.WARN),
                eq(InternalLogger.Target.USER),
                capture(),
                eq(null),
                eq(false),
                eq(null)
            )
            assertThat(firstValue()).startsWith(
                "[Datadog Flags] Attempted to create a FlagsClient named 'default', but one already exists."
            )
        }
    }

    @Test
    fun `M log both modes W Builder#build() {named client already exists}`() {
        // Given
        whenever(mockSdkCore.timeProvider).thenReturn(mock())
        whenever(mockSdkCore.createSingleThreadExecutorService(any())).thenReturn(mock())
        whenever(mockSdkCore.createOkHttpCallFactory(any())).thenReturn(mock())
        val existingClient = FlagsClient.Builder(sdkCore = mockSdkCore).build()

        // When
        val client = FlagsClient.Builder(sdkCore = mockSdkCore)
            .experimentationOptOutMode(ExperimentationOptOutMode.IMMEDIATE).build()

        // Then
        assertThat(client).isSameAs(existingClient)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            "[Datadog Flags] Attempted to create a FlagsClient named 'default' with experimentation " +
                "opt-out mode IMMEDIATE, but one already exists with mode DISABLED. " +
                "The existing client will be used. Use a separate client name for each mode."
        )
    }

    // endregion

    // region get() API Tests

    @Test
    fun `M return NoOpClient W get() {flags feature not enabled}`() {
        // Given - create a mock SDK core with no feature enabled
        val mockUninitializedCore = mock<FeatureSdkCore>()
        val mockLogger = mock<InternalLogger>()
        whenever(mockUninitializedCore.internalLogger).thenReturn(mockLogger)
        whenever(mockUninitializedCore.getFeature(FLAGS_FEATURE_NAME)).thenReturn(null)
        whenever(mockUninitializedCore.name).thenReturn("test-sdk")

        // When
        val client = FlagsClient.get(sdkCore = mockUninitializedCore)

        // Then - should return NoOpClient
        assertThat(client).isInstanceOf(NoOpFlagsClient::class.java)

        // Verify error was logged
        argumentCaptor<() -> String> {
            verify(mockLogger).log(
                eq(InternalLogger.Level.ERROR),
                eq(InternalLogger.Target.USER),
                capture(),
                eq(null),
                eq(false),
                eq(null)
            )
            assertThat(firstValue()).isEqualTo("Flags feature is not enabled. Returning NoOpFlagsClient.")
        }
    }

    @Test
    fun `M log critical error W get() {client doesn't exist}`() {
        // When - get default client when it doesn't exist
        val client = FlagsClient.get(sdkCore = mockSdkCore)

        // Then - should log critical error
        assertThat(client).isInstanceOf(NoOpFlagsClient::class.java)
        argumentCaptor<() -> String> {
            verify(mockInternalLogger).log(
                eq(InternalLogger.Level.ERROR),
                eq(InternalLogger.Target.USER),
                capture(),
                eq(null),
                eq(false),
                eq(null)
            )
            assertThat(firstValue()).startsWith(
                "[Datadog Flags] No FlagsClient with name 'default' exists for SDK instance 'test-sdk'."
            )
        }
    }

    @Test
    fun `M return NoOpClient W get(name) {custom name doesn't exist}`(@StringForgery fakeClientName: String) {
        // When - get custom-named client when it doesn't exist
        val client = FlagsClient.get(name = fakeClientName, sdkCore = mockSdkCore)

        // Then - should return NoOpClient (no auto-creation)
        assertThat(client).isInstanceOf(NoOpFlagsClient::class.java)
    }

    // endregion

    private fun createClient(configuration: FlagsConfiguration, name: String) {
        whenever(mockClientSdkCore.internalLogger).thenReturn(mockInternalLogger)
        whenever(mockClientSdkCore.timeProvider).thenReturn(mock())
        whenever(mockClientSdkCore.createSingleThreadExecutorService(any())).thenReturn(mock<ExecutorService>())
        whenever(mockClientSdkCore.createOkHttpCallFactory(any())).thenReturn(mock<Call.Factory>())
        whenever(mockClientFeatureScope.dataStore).thenReturn(mockClientDataStore)
        whenever(mockClientSdkCore.getFeature(FLAGS_FEATURE_NAME)).thenReturn(mockClientFeatureScope)
        FlagsClient.createInternal(
            configuration = configuration,
            featureSdkCore = mockClientSdkCore,
            flagsFeature = FlagsFeature(mockClientSdkCore, configuration),
            evaluationsFeature = null,
            name = name,
            evaluationTelemetryOptOutParameterEnabled = false
        )
    }

    private fun debugRecord(event: String): JSONObject {
        val messages = argumentCaptor<() -> String> {
            verify(mockInternalLogger, atLeastOnce()).log(
                eq(InternalLogger.Level.DEBUG),
                eq(InternalLogger.Target.USER),
                capture(),
                isNull(),
                eq(false),
                isNull()
            )
        }.allValues.map { it() }
        return messages
            .filter { it.startsWith("$DEBUG_RECORD_PREFIX{") }
            .map { JSONObject(it.removePrefix(DEBUG_RECORD_PREFIX)) }
            .single { it.getString("event") == event }
    }

    companion object {
        private const val DEBUG_RECORD_PREFIX = "${FlagsFeature.LOG_TAG} "
    }
}
