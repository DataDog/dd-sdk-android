/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.exposure

import com.datadog.android.flags._FlagsInternalProxy
import dev.openfeature.kotlin.sdk.EvaluationContext
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.FlagValueType
import dev.openfeature.kotlin.sdk.HookContext
import dev.openfeature.kotlin.sdk.ProviderMetadata
import dev.openfeature.kotlin.sdk.Value
import dev.openfeature.kotlin.sdk.exceptions.ErrorCode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import com.datadog.android.flags.model.EvaluationContext as DatadogEvaluationContext

internal class DatadogTelemetryHookTest {
    @Test
    fun `M observe root with fallback timestamp W finallyAfter() {timestamp absent}`() {
        // Given
        val proxy = mock<_FlagsInternalProxy>()
        val hook = DatadogTelemetryHook(proxy, experimentationOptOutEnabled = false)
        val context = HookContext<Any>(
            "root",
            FlagValueType.BOOLEAN,
            false,
            null,
            null,
            object : ProviderMetadata { override val name = "Datadog" }
        )
        val details = FlagEvaluationDetails<Any>(
            flagKey = "root",
            value = true,
            metadata = EvaluationMetadata.builder().build()
        )

        // When
        hook.finallyAfter(context, details, emptyMap())

        // Then
        verify(proxy).observeOpenFeatureEvaluation(any(), any())
    }

    @Test
    fun `M retain attributes W finallyAfter() {successful exposure candidate}`() {
        // Given
        val proxy = mock<_FlagsInternalProxy>()
        val hook = DatadogTelemetryHook(proxy, experimentationOptOutEnabled = false)
        val evaluationContext = mock<EvaluationContext>()
        whenever(evaluationContext.getTargetingKey()).thenReturn("subject")
        whenever(evaluationContext.asMap()).thenReturn(mapOf("plan" to Value.String("pro")))
        val context = hookContext(evaluationContext)
        val details = FlagEvaluationDetails<Any>(
            flagKey = "root",
            value = true,
            reason = "TARGETING_MATCH",
            metadata = EvaluationMetadata.builder().build()
        )

        // When
        hook.finallyAfter(context, details, emptyMap())

        // Then
        val captured = argumentCaptor<DatadogEvaluationContext>()
        verify(proxy).observeOpenFeatureEvaluation(captured.capture(), any())
        assertThat(captured.firstValue.attributes).containsEntry("plan", "pro")
    }

    @Test
    fun `M avoid attributes W finallyAfter() {failed without full evaluation data}`() {
        // Given
        val proxy = mock<_FlagsInternalProxy>()
        val hook = DatadogTelemetryHook(proxy, experimentationOptOutEnabled = false)
        val evaluationContext = mock<EvaluationContext>()
        whenever(evaluationContext.getTargetingKey()).thenReturn("subject")
        val context = hookContext(evaluationContext)
        val details = FlagEvaluationDetails<Any>(
            flagKey = "root",
            value = false,
            reason = "ERROR",
            errorCode = ErrorCode.PROVIDER_NOT_READY,
            metadata = EvaluationMetadata.builder().build()
        )

        // When
        hook.finallyAfter(context, details, emptyMap())

        // Then
        val captured = argumentCaptor<DatadogEvaluationContext>()
        verify(proxy).observeOpenFeatureEvaluation(captured.capture(), any())
        assertThat(captured.firstValue.targetingKey).isEqualTo("subject")
        assertThat(captured.firstValue.attributes).isEmpty()
        verify(evaluationContext, never()).asMap()
    }

    private fun hookContext(evaluationContext: EvaluationContext) = HookContext<Any>(
        "root",
        FlagValueType.BOOLEAN,
        false,
        evaluationContext,
        null,
        object : ProviderMetadata { override val name = "Datadog" }
    )
}
