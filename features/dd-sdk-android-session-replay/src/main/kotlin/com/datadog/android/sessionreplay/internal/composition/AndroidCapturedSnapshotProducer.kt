/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Rect
import android.view.View
import androidx.annotation.MainThread
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.internal.TouchPrivacyManager
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedEmbeddedContentMapper
import com.datadog.android.sessionreplay.internal.putTouchOverrideArea
import com.datadog.android.sessionreplay.internal.utils.MiscUtils
import com.datadog.android.sessionreplay.utils.DefaultViewIdentifierResolver
import com.datadog.android.sessionreplay.utils.ViewIdentifierResolver

/**
 * Copies all supported windows in one UI turn; final tree construction belongs to the worker.
 * Retains one identity factory per RUM view so native, Compose, and screen-root identities remain
 * stable across generations for incremental diffing.
 */
internal class AndroidCapturedSnapshotProducer(
    private val windowSource: ActiveWindowSource,
    private val scopeProvider: RumViewScopeProvider,
    private val timeProvider: TimeProvider,
    private val traversal: AndroidWindowTraversal,
    private val touchPrivacyManager: TouchPrivacyManager,
    private val viewIdentifierResolver: ViewIdentifierResolver = DefaultViewIdentifierResolver,
    private val isMainThreadWindow: (View) -> Boolean = { view -> isAttachedToMainLooper(view) },
    private val resolveViewportSize: (View) -> CapturedViewportSize = { window -> resolveWindowViewportSize(window) },
    private val embeddedContentMapper: CapturedEmbeddedContentMapper? = null
) : CapturedSnapshotProducer {
    private var retainedIdentityFactory: DefaultCapturedIdentityFactory? = null

    @MainThread
    @Suppress("ReturnCount", "LongMethod")
    override fun capture(context: CaptureGenerationContext): CapturedSnapshotInput? {
        val rumViewScope = scopeProvider.currentScope()
        if (rumViewScope == null) {
            if (context.shouldContinue()) {
                windowSource.clearTouchPrivacy()
                touchPrivacyManager.replaceCurrentTouchOverrideAreas(emptyMap())
            }
            return null
        }
        val windowSnapshot = windowSource.snapshot()
        val windows = windowSnapshot.windows.filter(isMainThreadWindow)
        if (windows.isEmpty()) {
            if (context.shouldContinue() && windowSource.isCurrent(windowSnapshot)) {
                windowSource.clearTouchPrivacy()
                touchPrivacyManager.replaceCurrentTouchOverrideAreas(emptyMap())
            }
            return null
        }
        val identityFactory = identityFactoryFor(rumViewScope.scope)
        embeddedContentMapper?.beginCapture(rumViewScope.scope)
        val captured = copyWindows(windows, identityFactory, context, rumViewScope.viewUrl) {
            canContinueCapture(context, rumViewScope, windowSnapshot)
        } ?: return null

        @Suppress("UnsafeThirdPartyFunctionCall") // Non-empty: an empty window list returned above.
        val snapshot = CapturedNativeSnapshot(
            timeProvider.getDeviceTimestampMillis() + rumViewScope.viewTimeOffsetMs,
            rumViewScope.scope,
            captured.windows,
            resolveViewportSize(windows.first()),
            captured.pendingPixelCaptures,
            identityFactory
        )
        if (!canContinueCapture(context, rumViewScope, windowSnapshot) || windows.any { !isMainThreadWindow(it) }) {
            return null
        }
        // Only a complete copy publishes touch overrides; abandoned copies leave no staging state.
        val completedSnapshot = snapshot.copy(
            // Hidden slots advance only after every window was copied successfully.
            hiddenEmbeddedWireframes = embeddedContentMapper?.finishCapture() ?: emptyList()
        )
        windowSource.publishTouchPrivacy(
            windowSnapshot,
            captured.roots,
            rumViewScope.scope,
            captured.touchOverridesByWindow,
            captured.windowsRequiringTouchPrivacyCapture
        ) {
            touchPrivacyManager.replaceCurrentTouchOverrideAreas(captured.touchOverrideAreas)
        }
        // With every window filtered out there is nothing to record.
        return completedSnapshot.takeIf { captured.windows.isNotEmpty() }
    }

    @MainThread
    @Suppress("ReturnCount") // Stale roots and aborted traversal discard all capture-owned accumulation.
    private fun copyWindows(
        windows: List<View>,
        identityFactory: CapturedIdentityFactory,
        context: CaptureGenerationContext,
        viewUrl: String?,
        canContinue: () -> Boolean
    ): CopiedWindows? {
        val captured = CopiedWindows()
        for (window in windows) {
            if (!canContinue() || !isMainThreadWindow(window)) return null
            val identity = identityFactory.window(viewIdentifierResolver.resolveViewId(window).toString())
            when (val result = traversal.traverseWindow(window, identity, identityFactory, context, viewUrl)) {
                is WindowCopyResult.Present -> captured.absorb(window, result)
                WindowCopyResult.Filtered -> Unit
                WindowCopyResult.Aborted -> return null
            }
        }
        return captured
    }

    private class CopiedWindows {
        val windows = mutableListOf<CapturedNativeWindow>()
        val roots = mutableListOf<View>()
        val pendingPixelCaptures = mutableListOf<PendingPixelCapture>()
        val touchOverrideAreas = mutableMapOf<Rect, TouchPrivacy>()
        val touchOverridesByWindow = mutableMapOf<View, Map<Rect, TouchPrivacy>>()
        val windowsRequiringTouchPrivacyCapture = mutableSetOf<View>()

        fun absorb(root: View, result: WindowCopyResult.Present) {
            windows += result.window
            roots += root
            pendingPixelCaptures += result.window.pendingPixelCaptures
            result.touchOverrideAreas.forEach { (bounds, privacy) ->
                touchOverrideAreas.putTouchOverrideArea(bounds, privacy)
            }
            touchOverridesByWindow[root] = result.touchOverrideAreas
            if (result.requiresTouchPrivacyCapture) windowsRequiringTouchPrivacyCapture += root
        }
    }

    private fun identityFactoryFor(scope: RumViewIdentityScope): DefaultCapturedIdentityFactory {
        val factory = retainedIdentityFactory?.takeIf { it.scope == scope }
            ?: DefaultCapturedIdentityFactory(scope).also { retainedIdentityFactory = it }
        factory.beginCapture()
        return factory
    }

    private fun canContinueCapture(
        context: CaptureGenerationContext,
        rumViewScope: CapturedRumViewScope,
        windowSnapshot: ActiveWindowSource.Snapshot
    ): Boolean = context.shouldContinue() &&
        scopeProvider.currentScope()?.scope == rumViewScope.scope &&
        windowSource.isCurrent(windowSnapshot)
}

// Same window metrics as the legacy recorder, read from the first window's context like WindowsOnDrawListener.
private fun resolveWindowViewportSize(window: View): CapturedViewportSize {
    val screenBounds = MiscUtils.resolveSystemInformation(window.context).screenBounds
    return CapturedViewportSize(screenBounds.width, screenBounds.height)
}
