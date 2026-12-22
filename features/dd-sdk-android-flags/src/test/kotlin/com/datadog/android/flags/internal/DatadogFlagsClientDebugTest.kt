/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.internal.diagnostics.FlagsDebugEvent
import com.datadog.android.flags.internal.diagnostics.FlagsDebugLogger
import com.datadog.android.flags.internal.diagnostics.LogcatFlagsDebugLogger
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.evaluation.EvaluationsManager
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut
import com.datadog.android.flags.internal.model.FlagEvaluationSnapshot
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.VariationType
import com.datadog.android.flags.internal.repository.FlagsRepository
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.time.TimeProvider
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class DatadogFlagsClientDebugTest {

    @Mock
    lateinit var mockFeatureSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockFlagsRepository: FlagsRepository

    @Mock
    lateinit var mockEvaluationsManager: EvaluationsManager

    @Mock
    lateinit var mockProcessor: EventsProcessor

    @Mock
    lateinit var mockEvaluationsFeature: EvaluationsFeature

    @Mock
    lateinit var mockRumEvaluationLogger: RumEvaluationLogger

    @Mock
    lateinit var mockFlagsStateManager: FlagsStateManager

    @Mock
    lateinit var mockDebugLogger: FlagsDebugLogger

    @Mock
    lateinit var mockEvaluationDebugLogger: FlagsDebugLogger

    @StringForgery
    lateinit var fakeFlagKey: String

    private lateinit var fakeContext: EvaluationContext
    private lateinit var fakeFlag: PrecomputedFlag
    private lateinit var testedClient: DatadogFlagsClient

    @BeforeEach
    fun `set up`(forge: Forge) {
        whenever(mockFeatureSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockDebugLogger.child(FlagsDebugEvent.COMPONENT_EVALUATION)) doReturn mockEvaluationDebugLogger
        fakeContext = forge.getForgery()
        fakeFlag = forge.getForgery<PrecomputedFlag>().copy(
            variationType = VariationType.BOOLEAN.value,
            variationValue = "true",
            allocationKey = forge.anAlphabeticalString(),
            variationKey = forge.anAlphabeticalString(),
            extraLogging = JSONObject(),
            doLog = true
        )
        testedClient = newClient(mockDebugLogger, rumIntegrationEnabled = false)
    }

    @Test
    fun `M write the evaluation W resolveBooleanValue() {flag installed}`() {
        // Given
        installFlag()

        // When
        val result = testedClient.resolveBooleanValue(fakeFlagKey, false)

        // Then
        assertThat(result).isTrue()
        val details = capturedDetails(mockEvaluationDebugLogger, FlagsDebugEvent.EVALUATION_COMPLETED)
        assertThat(details["flagKey"]).isEqualTo(fakeFlagKey)
        assertThat(details["requestedType"]).isEqualTo(FlagValueConverter.getTypeName(Boolean::class))
        assertThat(details["defaultValue"]).isEqualTo(false)
        assertThat(details["value"]).isEqualTo(true)
        assertThat(details["variant"]).isEqualTo(fakeFlag.variationKey)
        assertThat(details["allocationKey"]).isEqualTo(fakeFlag.allocationKey)
        assertThat(details["reason"]).isEqualTo(fakeFlag.reason)
        assertThat((details["context"] as Map<*, *>)["targetingKey"]).isEqualTo(fakeContext.targetingKey)
    }

    @Test
    fun `M write the error W resolve() {no flags installed}`(
        @StringForgery fakeDefaultValue: String
    ) {
        // When
        val result = testedClient.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(result.errorCode).isEqualTo(ErrorCode.PROVIDER_NOT_READY)
        val details = capturedDetails(mockEvaluationDebugLogger, FlagsDebugEvent.EVALUATION_COMPLETED)
        assertThat(details["value"]).isEqualTo(fakeDefaultValue)
        assertThat(details["reason"]).isEqualTo("ERROR")
        assertThat(details["errorCode"]).isEqualTo(ErrorCode.PROVIDER_NOT_READY.name)
        assertThat(details["errorMessage"]).isNotNull()
    }

    @Test
    fun `M write the exposure decision W resolveBooleanValue() {exposure already recorded or not}`(
        @BoolForgery fakeDuplicate: Boolean
    ) {
        // Given
        installFlag()
        whenever(mockProcessor.processEvent(eq(fakeFlagKey), eq(fakeContext), eq(fakeFlag))) doReturn fakeDuplicate

        // When
        testedClient.resolveBooleanValue(fakeFlagKey, false)

        // Then
        val details = capturedDetails(mockEvaluationDebugLogger, FlagsDebugEvent.EXPOSURE_DECISION)
        assertThat(details["flagKey"]).isEqualTo(fakeFlagKey)
        assertThat(details["decision"]).isEqualTo(if (fakeDuplicate) "skipped" else "recorded")
        assertThat(details["reason"]).isEqualTo(if (fakeDuplicate) "duplicate" else null)
    }

    @Test
    fun `M write the skipped decision W resolveDeferringExposure() {flag without an exposure}`(forge: Forge) {
        // Given
        val (flag, fakeReason) = forge.anElementFrom(
            fakeFlag.copy(doLog = false) to "do_log_false",
            fakeFlag.copy(allocationKey = "") to "missing_allocation",
            fakeFlag.copy(variationKey = "") to "missing_variant"
        )
        fakeFlag = flag
        installFlag()

        // When
        val result = testedClient.resolveDeferringExposure(fakeFlagKey, false)

        // Then
        assertThat(result.recordExposure as Any?).isNull()
        val details = capturedDetails(mockEvaluationDebugLogger, FlagsDebugEvent.EXPOSURE_DECISION)
        assertThat(details["flagKey"]).isEqualTo(fakeFlagKey)
        assertThat(details["decision"]).isEqualTo("skipped")
        assertThat(details["reason"]).isEqualTo(fakeReason)
    }

    @Test
    fun `M write the decision on record W resolveDeferringExposure() + recordExposure()`(
        @BoolForgery fakeDuplicate: Boolean
    ) {
        // Given
        installFlag()
        whenever(mockProcessor.processEvent(fakeFlagKey, fakeContext, fakeFlag)) doReturn fakeDuplicate
        val resolution = testedClient.resolveDeferringExposure(fakeFlagKey, false)
        verify(mockEvaluationDebugLogger, never()).event(eq(FlagsDebugEvent.EXPOSURE_DECISION), any())

        // When
        checkNotNull(resolution.recordExposure).invoke()

        // Then
        val details = capturedDetails(mockEvaluationDebugLogger, FlagsDebugEvent.EXPOSURE_DECISION)
        assertThat(details["decision"]).isEqualTo(if (fakeDuplicate) "skipped" else "recorded")
        assertThat(details["reason"]).isEqualTo(if (fakeDuplicate) "duplicate" else null)
    }

    @Test
    fun `M write the skipped decision W resolveDeferringExposure() + recordExposure() {newer context}`(
        @StringForgery fakeSuffix: String
    ) {
        // Given
        val policy = ExperimentationOptOut(ExperimentationOptOutMode.IMMEDIATE)
        policy.prepare(fakeContext)
        testedClient = newClient(mockDebugLogger, rumIntegrationEnabled = false, experimentationOptOut = policy)
        installFlag()
        val resolution = testedClient.resolveDeferringExposure(fakeFlagKey, false)
        policy.prepare(EvaluationContext(fakeContext.targetingKey + fakeSuffix))

        // When
        checkNotNull(resolution.recordExposure).invoke()

        // Then
        val details = capturedDetails(mockEvaluationDebugLogger, FlagsDebugEvent.EXPOSURE_DECISION)
        assertThat(details["decision"]).isEqualTo("skipped")
        assertThat(details["reason"]).isEqualTo("context_not_current")
    }

    @Test
    fun `M write the RUM annotation W resolveBooleanValue() {RUM integration enabled}`() {
        // Given
        testedClient = newClient(mockDebugLogger, rumIntegrationEnabled = true)
        installFlag()

        // When
        testedClient.resolveBooleanValue(fakeFlagKey, false)

        // Then
        val details = capturedDetails(mockEvaluationDebugLogger, FlagsDebugEvent.RUM_ANNOTATION)
        assertThat(details["flagKey"]).isEqualTo(fakeFlagKey)
        assertThat(details["value"]).isEqualTo(fakeFlag.variationKey)
        assertThat(details["rumFeatureRegistered"]).isEqualTo(true)
    }

    @Test
    fun `M omit the assignment credential W setEvaluationContext()`(
        @StringForgery fakeToken: String
    ) {
        // Given
        val fakeAttributes = fakeContext.attributes + (AssignmentAuthorization.ATTRIBUTE to fakeToken)

        // When
        testedClient.setEvaluationContext(fakeContext.copy(attributes = fakeAttributes), null)

        // Then
        val details = capturedDetails(mockDebugLogger, FlagsDebugEvent.CONTEXT_RECEIVED)
        val context = details["context"] as Map<*, *>
        assertThat(context["attributes"]).isEqualTo(fakeContext.attributes)
        assertThat(details["assignmentCredentialPresent"]).isEqualTo(true)
        assertThat(details.toString()).doesNotContain(fakeToken)
    }

    @Test
    fun `M write the final state W stop()`() {
        // Given
        whenever(mockFlagsStateManager.getCurrentState()) doReturn FlagsClientState.Ready

        // When
        testedClient.stop()

        // Then
        verify(mockEvaluationsManager).stop()
        val details = capturedDetails(mockDebugLogger, FlagsDebugEvent.SHUTDOWN_COMPLETED)
        assertThat(details["state"]).isEqualTo("READY")
    }

    @Test
    fun `M return the flag value W resolveBooleanValue() {debug record sink throws}`(
        @StringForgery fakeClientName: String,
        @StringForgery fakeInstanceId: String,
        @StringForgery fakeMessage: String
    ) {
        // Given
        whenever(
            mockInternalLogger.log(
                eq(InternalLogger.Level.DEBUG),
                eq(InternalLogger.Target.USER),
                any(),
                anyOrNull(),
                any(),
                anyOrNull()
            )
        ) doAnswer {
            it.getArgument<() -> String>(2).invoke()
            error(fakeMessage)
        }
        val debugLogger = LogcatFlagsDebugLogger(mockInternalLogger, mockTimeProvider, fakeClientName, fakeInstanceId)
        testedClient = newClient(debugLogger, rumIntegrationEnabled = true)
        installFlag()

        // When
        var result = false
        assertDoesNotThrow { result = testedClient.resolveBooleanValue(fakeFlagKey, false) }

        // Then
        assertThat(result).isTrue()
        verify(mockProcessor).processEvent(eq(fakeFlagKey), eq(fakeContext), eq(fakeFlag))
        verify(mockRumEvaluationLogger).logEvaluation(fakeFlagKey, fakeFlag.variationKey)
    }

    private fun newClient(
        debugLogger: FlagsDebugLogger,
        rumIntegrationEnabled: Boolean,
        experimentationOptOut: ExperimentationOptOut = ExperimentationOptOut()
    ) = DatadogFlagsClient(
        featureSdkCore = mockFeatureSdkCore,
        evaluationsManager = mockEvaluationsManager,
        flagsRepository = mockFlagsRepository,
        flagsConfiguration = FlagsConfiguration.Builder().trackEvaluations(true)
            .rumIntegrationEnabled(rumIntegrationEnabled)
            .build(),
        rumEvaluationLogger = mockRumEvaluationLogger,
        exposureProcessor = mockProcessor,
        evaluationsFeature = mockEvaluationsFeature,
        flagStateManager = mockFlagsStateManager,
        evaluationTelemetryOptOutParameterEnabled = false,
        experimentationOptOut = experimentationOptOut,
        debugLogger = debugLogger
    )

    private fun installFlag() {
        whenever(mockFlagsRepository.getEvaluationSnapshot(fakeFlagKey)) doReturn
            FlagEvaluationSnapshot(fakeFlag, fakeContext, fakeFlag.observeFullEvaluationData)
    }

    private fun capturedDetails(debugLogger: FlagsDebugLogger, event: String): Map<String, Any?> {
        val details = argumentCaptor<() -> Map<String, Any?>>()
        verify(debugLogger).event(eq(event), details.capture())
        return details.firstValue.invoke()
    }
}
