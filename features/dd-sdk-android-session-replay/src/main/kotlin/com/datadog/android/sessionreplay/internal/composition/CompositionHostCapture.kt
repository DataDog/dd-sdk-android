/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Rect
import android.view.View
import androidx.annotation.UiThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMappingContext
import com.datadog.android.sessionreplay.internal.composition.mapper.PixelCaptureEligibility
import com.datadog.android.sessionreplay.utils.GlobalBounds

/**
 * Calls the extension synchronously and returns native handoffs and pixel captures only after
 * decomposition succeeds.
 * Pending copies belong to each call; neither live Views nor copying callbacks are retained.
 */
internal class CompositionHostCapture(
    private val decomposer: CompositionHostDecomposer,
    private val internalLogger: InternalLogger,
    private val unclassifiedPixelCaptureUnavailableLabel: String?,
    private val canDetectPixelCaptureSize: (widthPx: Int, heightPx: Int) -> Boolean,
    private val sourceImageResources: CompositionSourceImageResources?,
    private val textResources: CompositionTextResources?
) {
    @UiThread
    fun canDecompose(view: View): Boolean =
        invokeDecomposer(false, HOST_RECOGNITION_FAILED_MESSAGE) { decomposer.canDecompose(view) }

    @UiThread
    fun readTouchOverrideAreas(view: View, shouldContinue: () -> Boolean): Map<Rect, TouchPrivacy>? =
        invokeDecomposer(null, TOUCH_PRIVACY_REFRESH_FAILED_MESSAGE) {
            decomposer.readTouchOverrideAreas(view, shouldContinue)
        }

    @UiThread
    fun capture(
        view: View,
        mappingContext: CapturedMappingContext,
        shouldContinue: () -> Boolean,
        copyNativeSubtree: (View, CapturedIdentity, EffectivePrivacy) -> WindowCopyResult.Present?
    ): Result? {
        val pendingNativeCopies = mutableListOf<WindowCopyResult.Present>()
        val pendingPixelCaptures = mutableListOf<PendingPixelCapture>()
        val request = CompositionHostDecomposeRequest(
            identityFactory = mappingContext.identityFactory,
            hostIdentity = mappingContext.ownerIdentity,
            screenDensity = mappingContext.screenDensity,
            hostBounds = mappingContext.bounds,
            imagePrivacy = mappingContext.imagePrivacy,
            textAndInputPrivacy = mappingContext.textAndInputPrivacy,
            hasOptionSelectorParent = mappingContext.hasOptionSelectorParent,
            internalLogger = internalLogger,
            shouldContinue = shouldContinue,
            pixelCapturePlaceholderLabelFor = { imagePrivacy, bounds ->
                PixelCaptureEligibility.placeholderLabelFor(
                    imagePrivacy,
                    GlobalBounds(bounds.x, bounds.y, bounds.width, bounds.height)
                )
            },
            unclassifiedPixelCaptureUnavailableLabel = unclassifiedPixelCaptureUnavailableLabel,
            canDetectPixelCaptureSize = canDetectPixelCaptureSize,
            sourceImageResources = sourceImageResources,
            textResources = textResources,
            pendingPixelCaptureSink = PendingPixelCaptureSink { pendingPixelCaptures += it },
            nativeViewHandoff = { interopView, childIdentity, imagePrivacy, textPrivacy ->
                val copy = if (shouldContinue()) {
                    copyNativeSubtree(
                        interopView,
                        childIdentity,
                        EffectivePrivacy(imagePrivacy, textPrivacy, mappingContext.hasOptionSelectorParent)
                    )
                } else {
                    null
                }
                if (copy == null) {
                    false
                } else {
                    pendingNativeCopies += copy
                    true
                }
            }
        )
        val result = if (shouldContinue()) {
            invokeDecomposer<CompositionHostDecomposeResult?>(null) { decomposer.decompose(view, request) }
        } else {
            null
        }
        return if (result != null && shouldContinue()) {
            Result(result, pendingNativeCopies, pendingPixelCaptures)
        } else {
            null
        }
    }

    @Suppress("TooGenericExceptionCaught") // Optional extension linkage failures must not escape onto the UI thread.
    private inline fun <T> invokeDecomposer(
        fallback: T,
        failureMessage: String = HOST_DECOMPOSITION_FAILED_MESSAGE,
        block: () -> T
    ): T = try {
        block()
    } catch (throwable: Throwable) {
        internalLogger.log(
            level = InternalLogger.Level.ERROR,
            target = InternalLogger.Target.TELEMETRY,
            messageBuilder = { failureMessage },
            throwable = throwable,
            onlyOnce = true
        )
        fallback
    }

    class Result(
        val decomposition: CompositionHostDecomposeResult,
        val nativeCopies: List<WindowCopyResult.Present>,
        val pixelCaptures: List<PendingPixelCapture>
    )

    private companion object {
        const val HOST_RECOGNITION_FAILED_MESSAGE =
            "Composition host recognition failed; capturing the view as a native view"
        const val HOST_DECOMPOSITION_FAILED_MESSAGE =
            "Composition host decomposition failed; leaving the host content out of the replay"
        const val TOUCH_PRIVACY_REFRESH_FAILED_MESSAGE =
            "Composition touch privacy refresh failed; skipping touch recording"
    }
}
