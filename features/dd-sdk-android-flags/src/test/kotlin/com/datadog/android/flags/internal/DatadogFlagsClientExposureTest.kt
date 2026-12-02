/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags._FlagsInternalProxy
import com.datadog.android.flags.internal.evaluation.EvaluationsManager
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut
import com.datadog.android.flags.internal.model.FlagEvaluationSnapshot
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.ResolvedDependencyEvaluation
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.model.VariationType
import com.datadog.android.flags.internal.repository.FlagsRepository
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.time.TimeProvider
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.DoubleForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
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
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.isNull
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.math.BigDecimal

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class DatadogFlagsClientExposureTest {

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

    @StringForgery
    lateinit var fakeFlagKey: String

    @StringForgery
    lateinit var fakeFeatureValue: String

    private lateinit var fakeContext: EvaluationContext
    private lateinit var fakeFlag: PrecomputedFlag
    private lateinit var testedClient: DatadogFlagsClient

    @BeforeEach
    fun `set up`(forge: Forge) {
        whenever(mockFeatureSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockFeatureSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn 1_700_000_000_123L
        fakeContext = EvaluationContext(forge.anAlphabeticalString())
        fakeFlag = forge.getForgery<PrecomputedFlag>().copy(
            variationType = VariationType.BOOLEAN.value,
            variationValue = "true",
            allocationKey = forge.anAlphabeticalString(),
            variationKey = forge.anAlphabeticalString(),
            extraLogging = JSONObject(),
            doLog = true,
            serialId = forge.aLong(min = 0L, max = Int.MAX_VALUE.toLong())
        )
        testedClient = newClient(ExperimentationOptOut())
    }

    @Test
    fun `M write one entry per feature and known destination W resolve() {split features}`(
        @StringForgery fakeEvaluationValue: String,
        @StringForgery fakeUnroutedValue: String,
        @DoubleForgery fakeExposureValue: Double
    ) {
        // Given
        install(
            fakeFlag.copy(
                features = listOf(
                    SplitFeature("holdout.key", fakeFeatureValue, listOf("HOOK")),
                    SplitFeature("holdout.should_include_in_holdout_analysis", false, listOf("HOOK", "FUTURE")),
                    SplitFeature("exposure", fakeExposureValue, listOf("EXPOSURE")),
                    SplitFeature("evaluation", fakeEvaluationValue, listOf("EVALUATION", "HOOK")),
                    SplitFeature("nowhere", fakeUnroutedValue, listOf("FUTURE"))
                )
            )
        )

        // When
        val result = testedClient.resolve(fakeFlagKey, false)

        // Then
        assertThat(result.flagMetadata).isEqualTo(
            mapOf(
                "allocationKey" to fakeFlag.allocationKey,
                "__dd_observe_full_evaluation_data" to false,
                "__dd_feature.holdout.key" to fakeFeatureValue,
                "__dd_feature.holdout.should_include_in_holdout_analysis" to false,
                "__dd_feature.evaluation" to fakeEvaluationValue
            )
        )
    }

    @Test
    fun `M add no metadata entries W resolve() {no features}`() {
        // Given
        install(fakeFlag)

        // When
        val result = testedClient.resolve(fakeFlagKey, false)

        // Then
        assertThat(result.flagMetadata).isEqualTo(
            mapOf("allocationKey" to fakeFlag.allocationKey, "__dd_observe_full_evaluation_data" to false)
        )
    }

    @Test
    fun `M count EVALUATION features W resolve() {split features}`(@DoubleForgery fakeEvaluationValue: Double) {
        // Given
        install(
            fakeFlag.copy(
                features = listOf(
                    SplitFeature("hook", fakeFeatureValue, listOf("HOOK")),
                    SplitFeature("evaluation", fakeEvaluationValue, listOf("EVALUATION"))
                )
            )
        )

        // When
        testedClient.resolve(fakeFlagKey, false)

        // Then
        verify(mockEvaluationsFeature).processEvaluation(
            flagKey = eq(fakeFlagKey),
            context = eq(fakeContext),
            variantKey = eq(fakeFlag.variationKey),
            allocationKey = eq(fakeFlag.allocationKey),
            errorCode = isNull(),
            errorMessage = isNull(),
            observeFullEvaluationData = eq(false),
            telemetryTargetingKey = eq(fakeContext.targetingKey),
            preparedTargetingKey = anyOrNull(),
            features = eq(mapOf("evaluation" to fakeEvaluationValue))
        )
    }

    @Test
    fun `M record the exposure W resolve()`() {
        // Given
        install(fakeFlag)

        // When
        testedClient.resolve(fakeFlagKey, false)

        // Then
        verify(mockProcessor).processEvent(fakeFlagKey, fakeContext, fakeFlag)
    }

    @Test
    fun `M defer every observer W resolveForOpenFeature`() {
        install(fakeFlag)

        val result = testedClient.resolveForOpenFeature(fakeFlagKey, false)

        assertThat(result.value).isTrue()
        verify(mockProcessor).isEventRecorded(fakeFlagKey, fakeContext, fakeFlag)
        verify(mockProcessor, never()).processEvent(any(), any(), any())
        verifyNoInteractions(mockEvaluationsFeature, mockRumEvaluationLogger)
    }

    @Test
    fun `M admit parent then root from immutable facts W observeOpenFeatureEvaluation`() {
        val parent = record("parent", exposureCacheHit = true)
        val root = record("root", exposureCacheHit = false)
        whenever(mockProcessor.processEvent(eq("parent"), eq(fakeContext), any())) doReturn true
        whenever(mockProcessor.processEvent(eq("root"), eq(fakeContext), any())) doReturn false

        testedClient.observeOpenFeatureEvaluation(
            fakeContext,
            _FlagsInternalProxy.ExtendedEvaluationDetails(root, listOf(parent)),
            telemetryOptedOut = false
        )

        inOrder(mockProcessor) {
            verify(mockProcessor).processEvent(eq("parent"), eq(fakeContext), any())
            verify(mockProcessor).processEvent(eq("root"), eq(fakeContext), any())
        }
    }

    @Test
    fun `M evaluate and annotate selected parent without exposure W observeOpenFeatureEvaluation {doLog false}`() {
        testedClient = newClient(ExperimentationOptOut(), rumEnabled = true)
        val parent = record("parent", doLog = false)

        testedClient.observeOpenFeatureEvaluation(
            fakeContext,
            _FlagsInternalProxy.ExtendedEvaluationDetails(record("root"), listOf(parent)),
            telemetryOptedOut = false
        )

        verify(mockEvaluationsFeature).processEvaluationAt(
            flagKey = eq("parent"),
            context = eq(fakeContext),
            variantKey = eq("variant"),
            allocationKey = eq("allocation"),
            errorCode = isNull(),
            errorMessage = isNull(),
            observeFullEvaluationData = eq(false),
            telemetryTargetingKey = eq(fakeContext.targetingKey),
            preparedTargetingKey = anyOrNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(1_700_000_000_123L)
        )
        verify(mockRumEvaluationLogger).logEvaluation("parent", "variant")
        verify(mockProcessor, never()).processEvent(eq("parent"), any(), any())
    }

    @Test
    fun `M emit one canonical evaluation for failed parent W observeOpenFeatureEvaluation`() {
        testedClient = newClient(ExperimentationOptOut(), rumEnabled = true)
        val parent = record(
            "parent",
            reason = "ERROR",
            errorCode = "GENERAL",
            present = false,
            doLog = false
        )

        testedClient.observeOpenFeatureEvaluation(
            fakeContext,
            _FlagsInternalProxy.ExtendedEvaluationDetails(record("root"), listOf(parent)),
            telemetryOptedOut = false
        )

        verify(mockEvaluationsFeature, times(1)).processEvaluationAt(
            flagKey = eq("parent"),
            context = eq(fakeContext),
            variantKey = isNull(),
            allocationKey = isNull(),
            errorCode = eq("GENERAL"),
            errorMessage = isNull(),
            observeFullEvaluationData = eq(false),
            telemetryTargetingKey = eq(fakeContext.targetingKey),
            preparedTargetingKey = anyOrNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(1_700_000_000_123L)
        )
        verify(mockRumEvaluationLogger, never()).logEvaluation(eq("parent"), any())
        verify(mockProcessor, never()).processEvent(eq("parent"), any(), any())
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M apply privacy only to evaluation EVP W observeOpenFeatureEvaluation`(observeFull: Boolean) {
        val root = record("root", observeFullEvaluationData = observeFull)

        testedClient.observeOpenFeatureEvaluation(
            fakeContext,
            _FlagsInternalProxy.ExtendedEvaluationDetails(root, emptyList()),
            telemetryOptedOut = false
        )

        verify(mockEvaluationsFeature).processEvaluationAt(
            flagKey = eq("root"),
            context = eq(fakeContext),
            variantKey = eq("variant"),
            allocationKey = eq("allocation"),
            errorCode = isNull(),
            errorMessage = isNull(),
            observeFullEvaluationData = eq(observeFull),
            telemetryTargetingKey = eq(fakeContext.targetingKey),
            preparedTargetingKey = anyOrNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(1_700_000_000_123L)
        )
        verify(mockProcessor).processEvent(eq("root"), eq(fakeContext), any())
    }

    @Test
    fun `M continue admitting later records W observeOpenFeatureEvaluation {observer throws}`() {
        val first = record("first")
        val second = record("second")
        val root = record("root")
        doThrow(IllegalStateException("broken observer"))
            .whenever(mockProcessor).processEvent(eq("first"), eq(fakeContext), any())

        testedClient.observeOpenFeatureEvaluation(
            fakeContext,
            _FlagsInternalProxy.ExtendedEvaluationDetails(root, listOf(first, second)),
            telemetryOptedOut = false
        )

        verify(mockProcessor).processEvent(eq("second"), eq(fakeContext), any())
        verify(mockProcessor).processEvent(eq("root"), eq(fakeContext), any())
    }

    @Test
    fun `M avoid current repository state W observeOpenFeatureEvaluation`() {
        clearInvocations(mockFlagsRepository)

        testedClient.observeOpenFeatureEvaluation(
            fakeContext,
            _FlagsInternalProxy.ExtendedEvaluationDetails(record("root"), listOf(record("parent"))),
            telemetryOptedOut = false
        )

        verifyNoInteractions(mockFlagsRepository)
        inOrder(mockProcessor) {
            verify(mockProcessor).processEvent(eq("parent"), eq(fakeContext), any())
            verify(mockProcessor).processEvent(eq("root"), eq(fakeContext), any())
        }
    }

    @Test
    fun `M retain captured assignment after repository snapshot replacement W OpenFeature finalize`() {
        // Given
        install(fakeFlag)
        val proxy = _FlagsInternalProxy(testedClient)
        val resolved = testedClient.resolveForOpenFeature(fakeFlagKey, false)
        val capturedDetails = _FlagsInternalProxy.OpenFeatureEvaluationDetails(
            flagKey = fakeFlagKey,
            value = resolved.value,
            valueType = "boolean",
            variant = resolved.variant,
            reason = resolved.reason?.name,
            errorCode = resolved.errorCode?.name,
            errorMessage = resolved.errorMessage,
            metadata = _FlagsInternalProxy.FlagMetadataReader(resolved.flagMetadata::get)
        )
        val replacementContext = EvaluationContext("replacement-subject")
        val replacement = fakeFlag.copy(allocationKey = "replacement-allocation", variationKey = "replacement-variant")
        whenever(mockFlagsRepository.getEvaluationSnapshot(fakeFlagKey)) doReturn
            FlagEvaluationSnapshot(replacement, replacementContext, false)
        clearInvocations(mockFlagsRepository, mockProcessor)

        // When
        proxy.observeOpenFeatureEvaluation(fakeContext, capturedDetails)

        // Then
        verifyNoInteractions(mockFlagsRepository)
        val flag = argumentCaptor<UnparsedFlag>()
        verify(mockProcessor).processEvent(eq(fakeFlagKey), eq(fakeContext), flag.capture())
        assertThat(flag.firstValue.allocationKey).isEqualTo(fakeFlag.allocationKey)
        assertThat(flag.firstValue.variationKey).isEqualTo(fakeFlag.variationKey)
    }

    @Test
    fun `M suppress exposure and retain evaluations W observeOpenFeatureEvaluation {root error}`() {
        val parent = record("parent")
        val root = record("root", reason = "ERROR", errorCode = "GENERAL", present = false, doLog = false)

        testedClient.observeOpenFeatureEvaluation(
            fakeContext,
            _FlagsInternalProxy.ExtendedEvaluationDetails(root, listOf(parent)),
            telemetryOptedOut = false
        )

        verify(mockEvaluationsFeature).processEvaluationAt(
            flagKey = eq("parent"),
            context = eq(fakeContext),
            variantKey = eq("variant"),
            allocationKey = eq("allocation"),
            errorCode = isNull(),
            errorMessage = isNull(),
            observeFullEvaluationData = eq(false),
            telemetryTargetingKey = eq(fakeContext.targetingKey),
            preparedTargetingKey = anyOrNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(1_700_000_000_123L)
        )
        verify(mockEvaluationsFeature).processEvaluationAt(
            flagKey = eq("root"),
            context = eq(fakeContext),
            variantKey = isNull(),
            allocationKey = isNull(),
            errorCode = eq("GENERAL"),
            errorMessage = isNull(),
            observeFullEvaluationData = eq(false),
            telemetryTargetingKey = eq(fakeContext.targetingKey),
            preparedTargetingKey = anyOrNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(1_700_000_000_123L)
        )
        verify(mockProcessor, never()).processEvent(any(), any(), any())
    }

    @Test
    fun `M log successful dependencies and root to RUM in order W observeOpenFeatureEvaluation`() {
        testedClient = newClient(ExperimentationOptOut(), rumEnabled = true)
        val successful = record("successful-parent", present = false)
        val failed = record("failed-parent", reason = "ERROR", errorCode = "GENERAL", present = false)
        val root = record("root")

        testedClient.observeOpenFeatureEvaluation(
            fakeContext,
            _FlagsInternalProxy.ExtendedEvaluationDetails(root, listOf(successful, failed)),
            telemetryOptedOut = false
        )

        inOrder(mockRumEvaluationLogger) {
            verify(mockRumEvaluationLogger).logEvaluation("successful-parent", "variant")
            verify(mockRumEvaluationLogger).logEvaluation("root", "variant")
        }
    }

    @Test
    fun `M retain successful dependency RUM when root failed W observeOpenFeatureEvaluation`() {
        testedClient = newClient(ExperimentationOptOut(), rumEnabled = true)
        val root = record("root", reason = "ERROR", errorCode = "GENERAL", present = false)

        testedClient.observeOpenFeatureEvaluation(
            fakeContext,
            _FlagsInternalProxy.ExtendedEvaluationDetails(root, listOf(record("parent"))),
            telemetryOptedOut = false
        )

        verify(mockRumEvaluationLogger).logEvaluation("parent", "variant")
        verify(mockRumEvaluationLogger, never()).logEvaluation(eq("root"), any())
    }

    @Test
    fun `M retain rejected dependency RUM when direct root failed W resolveStringValue`() {
        testedClient = newClient(ExperimentationOptOut(), rumEnabled = true)
        val parent = fakeFlag.copy(variationKey = "parent-variant")
        install(
            fakeFlag,
            listOf(
                ResolvedDependencyEvaluation(
                    flagKey = "parent",
                    flag = parent,
                    isPresentInAssignment = false
                )
            )
        )

        testedClient.resolveStringValue(fakeFlagKey, "default")

        verify(mockRumEvaluationLogger).logEvaluation("parent", "parent-variant")
        verify(mockRumEvaluationLogger, never()).logEvaluation(eq(fakeFlagKey), any())
    }

    @Test
    fun `M drop reserved keys from extra logging W resolve()`(
        @StringForgery fakeLoggingKey: String,
        @StringForgery fakeLoggingValue: String
    ) {
        // Given
        install(
            fakeFlag.copy(
                doLog = false,
                extraLogging = JSONObject()
                    .put("__dd_do_log", true)
                    .put("__dd_exposure_cache_hit", false)
                    .put("__dd_feature.holdout.key", fakeFeatureValue)
                    .put(fakeLoggingKey, fakeLoggingValue)
            )
        )

        // When
        val result = testedClient.resolve(fakeFlagKey, false)

        // Then
        assertThat(result.flagMetadata).isEqualTo(
            mapOf(
                "allocationKey" to fakeFlag.allocationKey,
                "__dd_observe_full_evaluation_data" to false,
                fakeLoggingKey to fakeLoggingValue
            )
        )
    }

    private fun newClient(
        experimentationOptOut: ExperimentationOptOut,
        rumEnabled: Boolean = false
    ) = DatadogFlagsClient(
        featureSdkCore = mockFeatureSdkCore,
        evaluationsManager = mockEvaluationsManager,
        flagsRepository = mockFlagsRepository,
        flagsConfiguration = FlagsConfiguration.Builder().trackEvaluations(true).rumIntegrationEnabled(rumEnabled)
            .build(),
        rumEvaluationLogger = mockRumEvaluationLogger,
        exposureProcessor = mockProcessor,
        evaluationsFeature = mockEvaluationsFeature,
        flagStateManager = mockFlagsStateManager,
        evaluationTelemetryOptOutParameterEnabled = false,
        experimentationOptOut = experimentationOptOut
    )

    private fun install(
        flag: PrecomputedFlag,
        dependencyEvaluations: List<ResolvedDependencyEvaluation> = emptyList()
    ) {
        fakeFlag = flag
        whenever(mockFlagsRepository.getEvaluationSnapshot(fakeFlagKey)) doReturn
            FlagEvaluationSnapshot(
                flag,
                fakeContext,
                flag.observeFullEvaluationData,
                dependencyEvaluations = dependencyEvaluations
            )
    }

    private fun record(
        flagKey: String,
        reason: String = "TARGETING_MATCH",
        errorCode: String? = null,
        present: Boolean = true,
        doLog: Boolean = true,
        exposureCacheHit: Boolean? = false,
        observeFullEvaluationData: Boolean = false
    ) = _FlagsInternalProxy.DatadogEvaluationDetails(
        flagKey = flagKey,
        value = true,
        valueType = "boolean",
        variant = "variant",
        reason = reason,
        errorCode = errorCode,
        errorMessage = null,
        evaluatedAtMs = 1_700_000_000_123L,
        observeFullEvaluationData = observeFullEvaluationData,
        allocationKey = "allocation",
        targetingRuleKey = null,
        serialId = BigDecimal.valueOf(7),
        doLog = doLog,
        isPresentInAssignment = present,
        exposureCacheHit = exposureCacheHit,
        features = _FlagsInternalProxy.RoutedFeatureMaps(emptyMap(), emptyMap(), emptyMap())
    )
}
