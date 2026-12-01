/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace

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
import com.datadog.android.trace.api.tracer.DatadogTracer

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
 * @param tracer optional [DatadogTracer] to emit spans with. When `null`, reuses
 *   [com.datadog.android.trace.GlobalDatadogTracer] if it belongs to [sdkCore], or falls back to
 *   a cached tracer scoped to [sdkCore].
 * @param content the screen content containing one or more [DatadogTrace] composables.
 */
@ExperimentalTraceApi
@Composable
fun DatadogFirstRenderRoot(
    modifier: Modifier = Modifier,
    screenName: String = "screen",
    sdkCore: SdkCore = Datadog.getInstance(),
    tracer: DatadogTracer? = null,
    content: @Composable () -> Unit
) {
    val controller = remember(sdkCore, tracer) {
        val internalLogger = (sdkCore as? FeatureSdkCore)?.internalLogger ?: InternalLogger.UNBOUND
        FirstRenderController(
            rum = GlobalRumMonitor.get(sdkCore),
            tracer = resolveTracer(
                sdkCore = sdkCore,
                internalLogger = internalLogger,
                explicitTracer = tracer
            ),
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
    val controller = LocalDatadogFirstRender.current
    val firstRendered = remember(controller) { ImmutableHolder(false) }
    val compositionStartNs = controller?.nowNs() ?: 0L

    Box(
        modifier = modifier
            .datadogComposeTagSemantics(tag)
            // A tagged Box that draws nothing of its own produces zero wireframes in Session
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
            },
        propagateMinConstraints = true
    ) {
        content()
    }

    controller?.let { it.recordComposition(tag, compositionStartNs, it.nowNs()) }
}
