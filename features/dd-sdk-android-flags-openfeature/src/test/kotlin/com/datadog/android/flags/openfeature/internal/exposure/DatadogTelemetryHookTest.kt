/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.exposure

import com.datadog.android.flags._FlagsInternalProxy
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.FlagValueType
import dev.openfeature.kotlin.sdk.HookContext
import dev.openfeature.kotlin.sdk.ProviderMetadata
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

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
}
