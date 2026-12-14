/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

import com.datadog.android.flags.internal.model.DatadogFlagEvaluationDetails
import com.datadog.android.flags.internal.model.RoutedFeatureMaps
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.lint.InternalApi

/**
 * Narrow implementation contract between Datadog's separately published native and OpenFeature flag artifacts.
 *
 * This interface has public bytecode visibility only to cross that artifact boundary. It is not a supported customer
 * API and must not be used as a general-purpose escape hatch around [FlagsClient].
 */
@InternalApi
interface DatadogFlagTelemetryClient {
    /** Resolves without emitting telemetry; the OpenFeature final hook owns observation. */
    fun <T : Any> resolveForOpenFeature(flagKey: String, defaultValue: T): DatadogOpenFeatureResolution<T>

    /** Runs the shared telemetry processor from the final OpenFeature result. */
    fun processOpenFeatureTelemetry(
        details: DatadogFlagEvaluationDetails<*>,
        context: EvaluationContext
    ): Boolean?
}

/**
 * Root decision data that OpenFeature metadata cannot enumerate after provider conversion.
 *
 * This is an artifact-boundary implementation value, not a supported customer API or serialized transport.
 */
@InternalApi
data class DatadogOpenFeatureResolution<T : Any>(
    /** Native root evaluation details. */
    val details: ResolutionDetails<T>,
    /** Immutable assignment context used to resolve the root evaluation. */
    val context: EvaluationContext? = null,
    /** Immutable routed features that cannot be recovered from OpenFeature's non-iterable metadata. */
    val features: RoutedFeatureMaps? = null
)
