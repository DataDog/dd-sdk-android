/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace

import com.datadog.android.trace.ExperimentalTraceApi

/**
 * Marks a composable function for automatic first-render tracing by the Datadog Kotlin Compiler
 * Plugin.
 *
 * When processed by the compiler plugin, the annotated composable records its initial composition
 * and first-draw intervals under the enclosing [DatadogFirstRenderRoot] without requiring a manual
 * wrapper composable.
 *
 * @param tag optional stable identifier for this composable, used as the span resource name and
 *   `ui.compose.permanent_id` tag value. When empty, the compiler plugin derives a default tag.
 */
@ExperimentalTraceApi
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
annotation class DatadogTrace(val tag: String = "")
