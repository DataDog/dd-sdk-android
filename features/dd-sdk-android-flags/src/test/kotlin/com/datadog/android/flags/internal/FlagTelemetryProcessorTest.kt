/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.internal.aggregation.EvaluationTargetingKeyCache
import com.datadog.android.flags.internal.model.DatadogFlagEvaluationDetails
import com.datadog.android.flags.internal.model.ExtendedEvaluationDetails
import com.datadog.android.flags.internal.model.TelemetryDetailLevel
import com.datadog.android.flags.internal.model.TelemetryPolicy
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.utils.verifyLog
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

@ExtendWith(MockitoExtension::class)
internal class FlagTelemetryProcessorTest {

    @Mock lateinit var mockEvaluations: EvaluationsFeature

    @Mock lateinit var mockRum: RumEvaluationLogger

    @Mock lateinit var mockExposures: EventsProcessor

    @Mock lateinit var mockTargetingKeys: EvaluationTargetingKeyCache

    @Mock lateinit var mockLogger: InternalLogger

    private val context = EvaluationContext("subject")
    private lateinit var testedProcessor: FlagTelemetryProcessor

    @BeforeEach
    fun setUp() {
        testedProcessor = FlagTelemetryProcessor(
            mockEvaluations,
            mockRum,
            mockExposures,
            FlagsConfiguration.Builder().build(),
            mockTargetingKeys,
            mockLogger
        )
    }

    @Test
    fun `M emit evaluation RUM then exposure W process() {full policy and explicit miss}`() {
        // Given

        // When
        testedProcessor.process(details(cacheHit = false), context)

        // Then
        inOrder(mockEvaluations, mockRum, mockExposures) {
            verify(mockEvaluations).processEvaluationAt(
                flagKey = eq("flag"),
                context = eq(context),
                variantKey = eq("variant"),
                allocationKey = eq("allocation"),
                errorCode = anyOrNull(),
                errorMessage = anyOrNull(),
                observeFullEvaluationData = eq(true),
                telemetryTargetingKey = eq("subject"),
                preparedTargetingKey = anyOrNull(),
                features = eq(emptyMap()),
                evaluatedAtMs = eq(123)
            )
            verify(mockRum).logEvaluation("flag", true)
            verify(mockExposures).admitExposure("flag", context, "allocation", "variant", 7, emptyMap())
        }
    }

    @ParameterizedTest
    @EnumSource(TelemetryDetailLevel::class)
    fun `M apply root RUM policy matrix W process() {native details}`(level: TelemetryDetailLevel) {
        // Given

        // When
        testedProcessor.process(
            details(cacheHit = null).copy(
                telemetryPolicy = TelemetryPolicy(level, TelemetryDetailLevel.NONE)
            ),
            context
        )

        // Then
        if (level == TelemetryDetailLevel.NONE) {
            verify(mockRum, never()).logEvaluation(any(), any())
        } else {
            verify(mockRum).logEvaluation("flag", true)
        }
        verify(mockExposures, never()).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M detach structured native value before RUM W process()`() {
        // Given
        val value = JSONObject().apply {
            put("nested", JSONObject().put("enabled", true))
        }

        // When
        testedProcessor.process(details(cacheHit = null).copy(value = value), context)
        testedProcessor.process(details(cacheHit = null).copy(value = JSONObject(value.toString())), context)

        // Then
        verify(mockRum, times(2)).logEvaluation("flag", mapOf("nested" to mapOf("enabled" to true)))
    }

    @Test
    fun `M detach mutable native collections before RUM W process()`() {
        // Given
        val nested = mutableMapOf<String, Any?>("enabled" to true)
        val value = mutableMapOf<String, Any?>("nested" to nested)

        // When
        testedProcessor.process(details(cacheHit = null, value = value), context)
        nested["enabled"] = false
        value["added"] = true

        // Then
        verify(mockRum).logEvaluation("flag", mapOf("nested" to mapOf("enabled" to true)))
    }

    @Test
    fun `M skip structured value conversion W process() {no-op RUM logger}`() {
        // Given
        val throwingValue = object : AbstractMap<String, Any?>() {
            override val entries: Set<Map.Entry<String, Any?>>
                get() = error("structured value must not be traversed")
        }
        testedProcessor = FlagTelemetryProcessor(
            mockEvaluations,
            NoOpRumEvaluationLogger(),
            mockExposures,
            FlagsConfiguration.Builder().build(),
            mockTargetingKeys,
            mockLogger
        )

        // When
        testedProcessor.process(details(cacheHit = null).copy(value = throwingValue), context)

        // Then
        verifyNoInteractions(mockLogger)
    }

    @Test
    fun `M suppress exposure W process() {cache hit or verdict absent}`() {
        // Given

        // When
        testedProcessor.process(details(cacheHit = true), context)
        testedProcessor.process(details(cacheHit = null), context)

        // Then
        verify(mockExposures, never()).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M preserve long serial and reject unsupported numeric forms W process()`() {
        // Given
        val preciseLong = Long.MAX_VALUE - 1

        // When
        testedProcessor.process(details(cacheHit = false).copy(serialId = preciseLong), context)
        testedProcessor.process(details(cacheHit = false).copy(serialId = 7.5), context)
        testedProcessor.process(details(cacheHit = false).copy(serialId = Double.POSITIVE_INFINITY), context)

        // Then
        verify(mockExposures).admitExposure("flag", context, "allocation", "variant", preciseLong, emptyMap())
        verify(mockExposures, times(2)).admitExposure(
            "flag",
            context,
            "allocation",
            "variant",
            null,
            emptyMap()
        )
    }

    @Test
    fun `M retain evaluation but suppress RUM and exposure W process() {effective error}`() {
        // Given
        val error = details(cacheHit = false).copy(
            value = false,
            reason = "ERROR",
            errorCode = ErrorCode.GENERAL,
            errorMessage = "application hook failed"
        )

        // When
        testedProcessor.process(
            error,
            context
        )

        // Then
        verify(mockEvaluations).processEvaluationAt(
            flagKey = eq("flag"),
            context = eq(context),
            variantKey = anyOrNull(),
            allocationKey = anyOrNull(),
            errorCode = eq("GENERAL"),
            errorMessage = anyOrNull(),
            observeFullEvaluationData = eq(true),
            telemetryTargetingKey = eq("subject"),
            preparedTargetingKey = anyOrNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(123)
        )
        verify(mockRum, never()).logEvaluation(any(), any())
        verify(mockExposures, never()).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M retain evaluation but suppress RUM and exposure W process() {error reason without code}`() {
        // Given
        val error = details(cacheHit = false).copy(reason = "ERROR", errorCode = null)

        // When
        testedProcessor.process(
            error,
            context
        )

        // Then
        verify(mockEvaluations).processEvaluationAt(
            flagKey = eq("flag"),
            context = eq(context),
            variantKey = isNull(),
            allocationKey = isNull(),
            errorCode = isNull(),
            errorMessage = anyOrNull(),
            observeFullEvaluationData = eq(true),
            telemetryTargetingKey = eq("subject"),
            preparedTargetingKey = anyOrNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(123)
        )
        verify(mockRum, never()).logEvaluation(any(), any())
        verify(mockExposures, never()).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M retain evaluation but suppress RUM and exposure W process() {missing selected variant}`() {
        // Given
        val rejected = details(cacheHit = false).copy(variant = null, isPresentInAssignment = false)

        // When
        testedProcessor.process(
            rejected,
            context
        )

        // Then
        verify(mockEvaluations).processEvaluationAt(
            flagKey = eq("flag"),
            context = eq(context),
            variantKey = isNull(),
            allocationKey = isNull(),
            errorCode = anyOrNull(),
            errorMessage = anyOrNull(),
            observeFullEvaluationData = eq(true),
            telemetryTargetingKey = eq("subject"),
            preparedTargetingKey = anyOrNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(123)
        )
        verify(mockRum, never()).logEvaluation(any(), any())
        verify(mockExposures, never()).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M omit untrusted error message W process() {OpenFeature details}`() {
        // Given
        val error = details(cacheHit = false).copy(
            reason = "ERROR",
            errorCode = ErrorCode.GENERAL,
            errorMessage = "application-controlled secret"
        )

        // When
        testedProcessor.process(
            error,
            context
        )

        // Then
        verify(mockEvaluations).processEvaluationAt(
            flagKey = eq("flag"),
            context = eq(context),
            variantKey = anyOrNull(),
            allocationKey = anyOrNull(),
            errorCode = eq("GENERAL"),
            errorMessage = isNull(),
            observeFullEvaluationData = eq(true),
            telemetryTargetingKey = eq("subject"),
            preparedTargetingKey = anyOrNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(123)
        )
    }

    @Test
    fun `M isolate channel failures W process()`() {
        // Given
        val failure = IllegalStateException("evaluation failed")
        doThrow(failure).whenever(mockEvaluations).processEvaluationAt(
            any(),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
            any(),
            anyOrNull(),
            anyOrNull(),
            any(),
            anyOrNull()
        )

        // When
        testedProcessor.process(details(cacheHit = false), context)

        // Then
        verify(mockRum).logEvaluation("flag", true)
        verify(mockExposures).admitExposure("flag", context, "allocation", "variant", 7, emptyMap())
        mockLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.TELEMETRY,
            "Failed to record evaluation flag telemetry for 'flag'.",
            failure
        )
    }

    @Test
    fun `M emit only pseudonymous evaluation W process() {narrow policy}`() {
        // Given
        val pseudonymous = details(cacheHit = false).copy(
            telemetryPolicy = TelemetryPolicy(TelemetryDetailLevel.PSEUDONYMOUS, TelemetryDetailLevel.NONE)
        )

        // When
        testedProcessor.process(
            pseudonymous,
            context
        )

        // Then
        verify(mockEvaluations).processEvaluationAt(
            flagKey = eq("flag"),
            context = eq(context),
            variantKey = eq("variant"),
            allocationKey = eq("allocation"),
            errorCode = anyOrNull(),
            errorMessage = anyOrNull(),
            observeFullEvaluationData = eq(false),
            telemetryTargetingKey = eq("subject"),
            preparedTargetingKey = anyOrNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(123)
        )
        verify(mockRum).logEvaluation("flag", true)
        verify(mockExposures, never()).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M emit evaluation without subject data W process() {anonymous policy}`() {
        // Given
        val anonymous = details(cacheHit = false).copy(
            telemetryPolicy = TelemetryPolicy(TelemetryDetailLevel.ANONYMOUS, TelemetryDetailLevel.NONE)
        )

        // When
        testedProcessor.process(
            anonymous,
            context,
            telemetryTargetingKey = "subject",
            preparedTargetingKey = mock()
        )

        // Then
        verify(mockEvaluations).processEvaluationAt(
            flagKey = eq("flag"),
            context = isNull(),
            variantKey = eq("variant"),
            allocationKey = eq("allocation"),
            errorCode = anyOrNull(),
            errorMessage = anyOrNull(),
            observeFullEvaluationData = eq(false),
            telemetryTargetingKey = isNull(),
            preparedTargetingKey = isNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(123)
        )
        verify(mockTargetingKeys, never()).get(anyOrNull(), any())
        verify(mockRum).logEvaluation("flag", true)
        verify(mockExposures, never()).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M emit anonymous error but suppress all telemetry W process() {anonymous then none}`() {
        // Given
        val error = details(cacheHit = false).copy(
            variant = null,
            reason = "ERROR",
            errorCode = ErrorCode.FLAG_NOT_FOUND,
            isPresentInAssignment = false,
            telemetryPolicy = TelemetryPolicy(TelemetryDetailLevel.ANONYMOUS, TelemetryDetailLevel.NONE)
        )

        // When
        testedProcessor.process(error, context)
        testedProcessor.process(
            error.copy(
                telemetryPolicy = TelemetryPolicy(TelemetryDetailLevel.NONE, TelemetryDetailLevel.NONE)
            ),
            context
        )

        // Then
        verify(mockEvaluations).processEvaluationAt(
            flagKey = eq("flag"),
            context = isNull(),
            variantKey = isNull(),
            allocationKey = isNull(),
            errorCode = eq("FLAG_NOT_FOUND"),
            errorMessage = anyOrNull(),
            observeFullEvaluationData = eq(false),
            telemetryTargetingKey = isNull(),
            preparedTargetingKey = isNull(),
            features = eq(emptyMap()),
            evaluatedAtMs = eq(123)
        )
        verify(mockEvaluations, times(1)).processEvaluationAt(
            any(),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
            any(),
            anyOrNull(),
            anyOrNull(),
            any(),
            anyOrNull()
        )
        verify(mockRum, never()).logEvaluation(any(), any())
        verify(mockExposures, never()).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M process parents then root within every channel W process() {extended details}`() {
        // Given
        val first = details(false).copy(flagKey = "first", variant = "first-v", allocationKey = "first-a")
        val second = details(false).copy(
            flagKey = "second",
            variant = "second-v",
            allocationKey = "second-a"
        )
        val root = details(false).copy(flagKey = "root", variant = "root-v", allocationKey = "root-a")

        // When
        testedProcessor.process(ExtendedEvaluationDetails(root, listOf(first, second)), context)

        // Then
        inOrder(mockEvaluations, mockRum, mockExposures) {
            verify(mockEvaluations).processEvaluationAt(
                eq("first"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
                any(), anyOrNull(), anyOrNull(), any(), eq(123)
            )
            verify(mockEvaluations).processEvaluationAt(
                eq("second"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
                any(), anyOrNull(), anyOrNull(), any(), eq(123)
            )
            verify(mockEvaluations).processEvaluationAt(
                eq("root"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
                any(), anyOrNull(), anyOrNull(), any(), eq(123)
            )
            verify(mockRum).logEvaluation("first", true)
            verify(mockRum).logEvaluation("second", true)
            verify(mockRum).logEvaluation("root", true)
            verify(mockExposures).admitExposure("first", context, "first-a", "first-v", 7, emptyMap())
            verify(mockExposures).admitExposure("second", context, "second-a", "second-v", 7, emptyMap())
            verify(mockExposures).admitExposure("root", context, "root-a", "root-v", 7, emptyMap())
        }
    }

    @ParameterizedTest
    @EnumSource(TelemetryDetailLevel::class)
    fun `M apply inherited RUM policy to parent and root W process() {extended details}`(
        level: TelemetryDetailLevel
    ) {
        // Given
        val policy = TelemetryPolicy(level, TelemetryDetailLevel.NONE)
        val parent = details(null).copy(flagKey = "parent", telemetryPolicy = policy)
        val root = details(null).copy(flagKey = "root", telemetryPolicy = policy)

        // When
        testedProcessor.process(ExtendedEvaluationDetails(root, listOf(parent)), context)

        // Then
        if (level == TelemetryDetailLevel.NONE) {
            verify(mockRum, never()).logEvaluation(any(), any())
        } else {
            verify(mockRum).logEvaluation("parent", true)
            verify(mockRum).logEvaluation("root", true)
        }
        verify(mockExposures, never()).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M isolate one parent failure from later records and channels W process()`() {
        // Given
        doThrow(IllegalStateException("first failed")).whenever(mockEvaluations).processEvaluationAt(
            eq("first"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
            any(), anyOrNull(), anyOrNull(), any(), any()
        )
        val first = details(false).copy(flagKey = "first", variant = "first-v", allocationKey = "first-a")
        val second = details(false).copy(flagKey = "second", variant = "second-v", allocationKey = "second-a")
        val root = details(false).copy(flagKey = "root", variant = "root-v", allocationKey = "root-a")

        // When
        testedProcessor.process(ExtendedEvaluationDetails(root, listOf(first, second)), context)

        // Then
        verify(mockEvaluations).processEvaluationAt(
            eq("second"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
            any(), anyOrNull(), anyOrNull(), any(), eq(123)
        )
        verify(mockEvaluations).processEvaluationAt(
            eq("root"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
            any(), anyOrNull(), anyOrNull(), any(), eq(123)
        )
        verify(mockRum, times(3)).logEvaluation(any(), any())
        verify(mockExposures, times(3)).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M suppress all parent mockExposures W process() {root failed}`() {
        // Given
        val parent = details(false).copy(flagKey = "parent")
        val root = details(false).copy(
            flagKey = "root",
            reason = "ERROR",
            errorCode = ErrorCode.GENERAL
        )

        // When
        testedProcessor.process(ExtendedEvaluationDetails(root, listOf(parent)), context)

        // Then
        verify(mockExposures, never()).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
        verify(mockEvaluations, times(2)).processEvaluationAt(
            any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
            any(), anyOrNull(), anyOrNull(), any(), eq(123)
        )
        verify(mockRum, never()).logEvaluation(any(), any())
    }

    @Test
    fun `M retain parent evaluation but suppress parent RUM and exposure W process() {error reason without code}`() {
        // Given
        val parent = details(false).copy(flagKey = "parent", reason = "ERROR", errorCode = null)
        val root = details(null).copy(flagKey = "root", doLog = false)

        // When
        testedProcessor.process(ExtendedEvaluationDetails(root, listOf(parent)), context)

        // Then
        verify(mockEvaluations).processEvaluationAt(
            eq("parent"), anyOrNull(), isNull(), isNull(), isNull(), anyOrNull(),
            any(), anyOrNull(), anyOrNull(), any(), eq(123)
        )
        verify(mockRum, never()).logEvaluation(eq("parent"), any())
        verify(mockExposures, never()).admitExposure(eq("parent"), any(), any(), any(), anyOrNull(), any())
    }

    @Test
    fun `M admit only explicit parent cache miss W process()`() {
        // Given
        val miss = details(false).copy(flagKey = "miss", variant = "miss-v", allocationKey = "miss-a")
        val hit = details(true).copy(flagKey = "hit", variant = "hit-v", allocationKey = "hit-a")
        val absent = details(null).copy(flagKey = "absent", variant = "absent-v", allocationKey = "absent-a")
        val root = details(null).copy(flagKey = "root", doLog = false)

        assertThatExposure(miss, isExposure = true, shouldSend = true)
        assertThatExposure(hit, isExposure = true, shouldSend = false)
        assertThatExposure(absent, isExposure = true, shouldSend = false)

        // When
        testedProcessor.process(ExtendedEvaluationDetails(root, listOf(miss, hit, absent)), context)

        // Then
        verify(mockExposures).admitExposure("miss", context, "miss-a", "miss-v", 7, emptyMap())
        verify(mockExposures, times(1)).admitExposure(any(), any(), any(), any(), anyOrNull(), any())
    }

    private fun assertThatExposure(
        details: DatadogFlagEvaluationDetails<*>,
        isExposure: Boolean,
        shouldSend: Boolean
    ) {
        assertThat(details.isExposure()).isEqualTo(isExposure)
        assertThat(details.shouldSendExposure()).isEqualTo(shouldSend)
    }

    private fun details(cacheHit: Boolean?): DatadogFlagEvaluationDetails<Any> = DatadogFlagEvaluationDetails(
        flagKey = "flag",
        value = true,
        variant = "variant",
        reason = "TARGETING_MATCH",
        evaluatedAtMs = 123,
        telemetryPolicy = TelemetryPolicy(),
        allocationKey = "allocation",
        serialId = 7.0,
        doLog = true,
        isPresentInAssignment = true,
        exposureCacheHit = cacheHit
    )

    private fun <T : Any> details(cacheHit: Boolean?, value: T) = DatadogFlagEvaluationDetails(
        flagKey = "flag",
        value = value,
        variant = "variant",
        reason = "TARGETING_MATCH",
        evaluatedAtMs = 123,
        telemetryPolicy = TelemetryPolicy(),
        allocationKey = "allocation",
        serialId = 7.0,
        doLog = true,
        isPresentInAssignment = true,
        exposureCacheHit = cacheHit
    )
}
