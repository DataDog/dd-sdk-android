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
import com.datadog.android.flags.internal.model.TelemetryDetailLevel
import com.datadog.android.flags.internal.model.TelemetryPolicy
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.utils.verifyLog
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
        testedProcessor.process(details(cacheHit = null).copy(value = value), context)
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
}
