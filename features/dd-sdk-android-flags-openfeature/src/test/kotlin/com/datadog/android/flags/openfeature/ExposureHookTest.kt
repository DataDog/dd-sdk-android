/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags._FlagsInternalProxy
import com.datadog.android.flags.openfeature.internal.exposure.DatadogProviderMetadata
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.FlagValueType
import dev.openfeature.kotlin.sdk.HookContext
import dev.openfeature.kotlin.sdk.ProviderMetadata
import dev.openfeature.kotlin.sdk.exceptions.ErrorCode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.mock

internal class ExposureHookTest {
    @Test
    fun `M report eligible root with absent advisory verdict W finallyAfter`() {
        val evaluations = mutableListOf<ExposureEvaluation>()
        val proxy = _FlagsInternalProxy(mock<FlagsClient>())
        val providerMetadata = DatadogProviderMetadata("Datadog", proxy, InternalLogger.UNBOUND)
        val metadata = EvaluationMetadata.builder()
            .putString("allocationKey", "allocation")
            .putBoolean("__dd_do_log", true)
            .build()
        val details = FlagEvaluationDetails<Any>(
            flagKey = "root",
            value = true,
            variant = "variant",
            metadata = metadata
        )
        val context = HookContext<Any>("root", FlagValueType.BOOLEAN, false, null, null, providerMetadata)

        ExposureHook(evaluations::add).finallyAfter(context, details, emptyMap())

        val evaluation = evaluations.single()
        assertThat(evaluation.isExposure).isTrue()
        assertThat(evaluation.isCacheHit).isFalse()
        assertThat(evaluation.shouldSend()).isFalse()
    }

    @Test
    fun `M keep root callback when reserved envelope is invalid W finallyAfter`() {
        val evaluations = mutableListOf<ExposureEvaluation>()
        val proxy = _FlagsInternalProxy(mock<FlagsClient>())
        val providerMetadata = DatadogProviderMetadata("Datadog", proxy, InternalLogger.UNBOUND)
        val metadata = EvaluationMetadata.builder()
            .putString("__dd_extended_evaluation_details", "not-an-envelope")
            .build()
        val details = FlagEvaluationDetails<Any>("root", false, metadata = metadata)
        val context = HookContext<Any>("root", FlagValueType.BOOLEAN, false, null, null, providerMetadata)

        ExposureHook(evaluations::add).finallyAfter(context, details, emptyMap())

        assertThat(evaluations).singleElement().extracting("flagKey").isEqualTo("root")
    }

    @Test
    fun `M report dependencies before root with route isolation W finallyAfter`() {
        val evaluations = mutableListOf<ExposureEvaluation>()
        val fixture = fixture(evaluations::add)

        fixture.hook.finallyAfter(fixture.context, fixture.details, emptyMap())

        assertThat(evaluations.map { it.flagKey }).containsExactly("parent-a", "parent-b", "root")
        assertThat(evaluations[0].features).isEqualTo(mapOf("z" to "v"))
        assertThat(evaluations[1].isExposure).isFalse()
        assertThat(evaluations[2].features).isEqualTo(mapOf("root" to true))
    }

    @Test
    fun `M report parents and root as non-exposures W finallyAfter {client exposure tracking disabled}`() {
        val evaluations = mutableListOf<ExposureEvaluation>()
        val fixture = fixture(evaluations::add, exposureTrackingEnabled = false)

        fixture.hook.finallyAfter(fixture.context, fixture.details, emptyMap())

        assertThat(evaluations.map { it.flagKey }).containsExactly("parent-a", "parent-b", "root")
        assertThat(evaluations).allSatisfy {
            assertThat(it.isExposure).isFalse()
            assertThat(it.isCacheHit).isFalse()
            assertThat(it.shouldSend()).isFalse()
        }
    }

    @Test
    fun `M suppress all exposures when root failed W finallyAfter`() {
        val evaluations = mutableListOf<ExposureEvaluation>()
        val fixture = fixture(evaluations::add, rootError = true)

        fixture.hook.finallyAfter(fixture.context, fixture.details, emptyMap())

        assertThat(evaluations).allSatisfy { assertThat(it.isExposure).isFalse() }
    }

    @Test
    fun `M continue after callback exception W finallyAfter`() {
        val attempted = mutableListOf<String>()
        val fixture = fixture(callback = {
            attempted += it.flagKey
            if (it.flagKey == "parent-a") error("application failure")
        })

        fixture.hook.finallyAfter(fixture.context, fixture.details, emptyMap())

        assertThat(attempted).containsExactly("parent-a", "parent-b", "root")
    }

    @Test
    fun `M propagate callback Error W finallyAfter`() {
        val fixture = fixture(callback = { throw AssertionError("fatal") })

        assertThrows<AssertionError> {
            fixture.hook.finallyAfter(fixture.context, fixture.details, emptyMap())
        }
    }

    @Test
    fun `M ignore unsupported provider W finallyAfter`() {
        val evaluations = mutableListOf<ExposureEvaluation>()
        val fixture = fixture(evaluations::add)
        val unsupported = object : ProviderMetadata { override val name = "other" }
        val context = HookContext<Any>("root", FlagValueType.BOOLEAN, false, null, null, unsupported)

        fixture.hook.finallyAfter(context, fixture.details, emptyMap())

        assertThat(evaluations).isEmpty()
    }

    private fun fixture(
        callback: ExposureCallback,
        rootError: Boolean = false,
        exposureTrackingEnabled: Boolean = true
    ): Fixture {
        val proxy = _FlagsInternalProxy(mock<FlagsClient>())
        val providerMetadata = DatadogProviderMetadata(
            "Datadog",
            proxy,
            InternalLogger.UNBOUND,
            exposureTrackingEnabled
        )
        val metadata = EvaluationMetadata.builder()
            .putString("allocationKey", "root-allocation")
            .putBoolean("__dd_do_log", true)
            .putBoolean("__dd_exposure_cache_hit", true)
            .putString("__dd_routed_feature_keys", "[\"root\"]")
            .putBoolean("__dd_feature.root", true)
            .putString("__dd_extended_evaluation_details", GOLDEN_ENVELOPE)
            .build()
        val details = FlagEvaluationDetails<Any>(
            flagKey = "root",
            value = !rootError,
            variant = "root-variant",
            reason = if (rootError) "ERROR" else "TARGETING_MATCH",
            errorCode = if (rootError) ErrorCode.GENERAL else null,
            metadata = metadata
        )
        return Fixture(
            ExposureHook(callback),
            HookContext("root", FlagValueType.BOOLEAN, false, null, null, providerMetadata),
            details
        )
    }

    private data class Fixture(
        val hook: ExposureHook,
        val context: HookContext<Any>,
        val details: FlagEvaluationDetails<Any>
    )

    private companion object {
        const val GOLDEN_ENVELOPE =
            "{\"version\":1,\"parentEvaluations\":[{\"flagKey\":\"parent-a\",\"value\":true," +
                "\"valueType\":\"boolean\"," +
                "\"variant\":\"on\",\"reason\":\"TARGETING_MATCH\",\"allocationKey\":\"alloc\",\"serialId\":7," +
                "\"doLog\":true,\"isPresentInAssignment\":true,\"exposureCacheHit\":false," +
                "\"features\":{\"values\":[[\"a\",true],[\"z\",\"v\"]],\"publicHook\":[1]," +
                "\"exposureEvent\":[0],\"evaluationEvent\":[0,1]}},{\"flagKey\":\"parent-b\",\"reason\":\"ERROR\"," +
                "\"errorCode\":\"FLAG_NOT_FOUND\",\"doLog\":false,\"isPresentInAssignment\":false}]}"
    }
}
