/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace

import android.annotation.SuppressLint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.compose.trace.internal.FirstRenderController
import com.datadog.android.compose.trace.internal.ImmutableHolder
import com.datadog.android.compose.trace.internal.LocalDatadogFirstRender
import com.datadog.android.compose.trace.internal.datadogComposeTagSemantics
import com.datadog.android.compose.trace.internal.resolveTracer
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.trace.ExperimentalTraceApi

/**
 * Wraps a screen to measure its initial display as an APM span waterfall linked to a
 * `firstRendered` RUM resource and RUM operation.
 *
 * Provides the tracing controller to descendant [DatadogTrace] composables and emits the span tree
 * once the first full draw completes.
 *
 * @param modifier the [Modifier] to be applied to the root container.
 * @param screenName label included in diagnostic log messages.
 * @param sdkCore the [SdkCore] instance used to resolve the RUM monitor, tracer, and logger.
 * @param content the screen content containing one or more [DatadogTrace] composables.
 */
@ExperimentalTraceApi
@Composable
fun DatadogFirstRenderRoot(
    modifier: Modifier = Modifier,
    screenName: String = "screen",
    sdkCore: SdkCore = Datadog.getInstance(),
    content: @Composable () -> Unit
) {
    val controller = remember(sdkCore) {
        val internalLogger = (sdkCore as? FeatureSdkCore)?.internalLogger ?: InternalLogger.UNBOUND
        FirstRenderController(
            rum = GlobalRumMonitor.get(sdkCore),
            tracer = resolveTracer(sdkCore, internalLogger),
            internalLogger = internalLogger,
            screenName = screenName
        )
    }
    val firstDrawn = remember(controller) { ImmutableHolder(false) }

    DisposableEffect(controller) {
        controller.onCommit()
        onDispose {
            controller.onDispose()
        }
    }

    CompositionLocalProvider(LocalDatadogFirstRender provides controller) {
        Box(
            modifier = modifier.drawWithContent {
                drawContent()
                if (!firstDrawn.item) {
                    firstDrawn.item = true
                    controller.onFirstRenderComplete(controller.nowNs())
                }
            },
            propagateMinConstraints = true
        ) {
            content()
        }
    }
}

/**
 * Tags a composable so its initial composition and first draw become child spans of the enclosing
 * [DatadogFirstRenderRoot] initial-display trace. No-ops gracefully when used outside a
 * [DatadogFirstRenderRoot].
 *
 * Produces:
 * - a `ui.compose` span named [tag], covering the initial composition of [content]
 * - a `ui.render` span named [tag], covering the first draw pass of [content]
 *
 * Also writes the shared Compose tag semantics property and applies a transparent background so
 * Session Replay for Compose (when enabled) can stamp the matching `compose:<tag>`
 * `permanentId` on the wireframe.
 *
 * @param tag stable identifier for this composable, used as the span resource name and
 *   `ui.compose.permanent_id` tag value.
 * @param modifier the [Modifier] to be applied to the container.
 * @param content the composable content to trace.
 */
@ExperimentalTraceApi
@Composable
fun DatadogTrace(
    tag: String,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val compositionStartNs = instrumentedDatadogTraceCompositionStart()

    Box(
        modifier = modifier.instrumentedDatadogTraceRender(tag),
        propagateMinConstraints = true
    ) {
        content()
    }

    instrumentedDatadogTraceCompositionEnd(tag, compositionStartNs)
}

/**
 * Internal entry point reserved for the Datadog Kotlin Compiler Plugin to capture the start
 * timestamp of a traced composable's composition.
 *
 * Returns `0L` when invoked outside a [DatadogFirstRenderRoot].
 */
@ExperimentalTraceApi
@Composable
fun instrumentedDatadogTraceCompositionStart(): Long {
    return LocalDatadogFirstRender.current?.nowNs() ?: 0L
}

/**
 * Internal entry point reserved for the Datadog Kotlin Compiler Plugin to record the completed
 * composition interval of a traced composable.
 *
 * No-ops when [startNs] is `<= 0L` or when invoked outside a [DatadogFirstRenderRoot].
 *
 * @param tag stable identifier for the traced composable.
 * @param startNs monotonic timestamp in nanoseconds returned by
 *   [instrumentedDatadogTraceCompositionStart].
 */
@ExperimentalTraceApi
@Composable
// Lowercase name is intentional: matches the KCP auto-instrumentation hook naming convention.
@SuppressLint("ComposableNaming")
fun instrumentedDatadogTraceCompositionEnd(tag: String, startNs: Long) {
    if (startNs > 0L) {
        LocalDatadogFirstRender.current?.let { it.recordComposition(tag, startNs, it.nowNs()) }
    }
}

/**
 * Internal entry point reserved for the Datadog Kotlin Compiler Plugin to record a traced
 * composable's first draw interval and attach the shared Compose tag semantics property and
 * transparent background for Session Replay wireframe correlation.
 *
 * No-ops render recording gracefully when used outside a [DatadogFirstRenderRoot].
 *
 * @param tag stable identifier for the traced composable.
 */
@ExperimentalTraceApi
@Composable
// Intentional @Composable Modifier hook so KCP-instrumented call sites read LocalDatadogFirstRender
// and remember(controller) directly without allocating a ComposedModifier wrapper.
@SuppressLint("ComposableModifierFactory")
fun Modifier.instrumentedDatadogTraceRender(tag: String): Modifier {
    val controller = LocalDatadogFirstRender.current
    val firstRendered = remember(controller) { ImmutableHolder(false) }
    return this
        .datadogComposeTagSemantics(tag)
        // A tagged node that draws nothing of its own produces zero wireframes in Session
        // Replay for Compose, leaving nothing to attach permanentId to. A transparent
        // background registers a BackgroundElement in the modifier chain so Session Replay
        // emits one stampable wireframe without drawing anything visible.
        .background(Color.Transparent)
        .drawWithContent {
            val renderStartNs = if (!firstRendered.item) controller?.nowNs() ?: 0L else 0L
            drawContent()
            if (!firstRendered.item) {
                firstRendered.item = true
                controller?.let { it.recordRender(tag, renderStartNs, it.nowNs()) }
            }
        }
}
