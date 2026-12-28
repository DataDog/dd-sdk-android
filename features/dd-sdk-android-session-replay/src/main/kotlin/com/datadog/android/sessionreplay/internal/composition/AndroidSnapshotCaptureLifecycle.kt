/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Window
import androidx.annotation.MainThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.internal.SessionReplayLifecycleCallback
import com.datadog.android.sessionreplay.internal.recorder.ViewUtilsInternal
import com.datadog.android.sessionreplay.internal.recorder.WindowInspector
import com.datadog.android.sessionreplay.internal.recorder.WindowReflectionUtils
import com.datadog.android.sessionreplay.internal.recorder.callback.OnWindowRefreshedCallback
import java.util.Collections
import java.util.WeakHashMap

internal class AndroidSnapshotCaptureLifecycle(
    private val application: Application,
    private val interceptor: CompositionViewOnDrawInterceptor,
    private val touchInterceptor: CompositionWindowTouchInterceptor,
    private val internalLogger: InternalLogger,
    currentActivity: Activity? = null,
    private val uiHandler: Handler = Handler(Looper.getMainLooper()),
    private val windowProvider: () -> List<View> = {
        WindowInspector.getGlobalWindowViews(internalLogger)
    },
    private val windowFromDecorView: (View) -> Window? = {
        WindowReflectionUtils.getWindowFromDecorView(it, internalLogger)
    },
    private val isMainThreadWindow: (View) -> Boolean = { view -> isAttachedToMainLooper(view) },
    private val onActivityResumedStateChanged: (Activity, Boolean) -> Unit = { _, _ -> }
) : CompositionCaptureLifecycle, OnWindowRefreshedCallback {
    private val lifecycleCallback = SessionReplayLifecycleCallback(this)
    private val viewUtilsInternal = ViewUtilsInternal()
    private var isRunning = false
    private val pendingAttachmentListeners = mutableMapOf<View, View.OnAttachStateChangeListener>()

    // Decor views whose Window was just removed via lifecycle callback (e.g. onActivityPaused),
    // before Android necessarily detached them from the window manager - persistently so in
    // multi-window/split-screen, where a paused activity's window stays fully attached and visible.
    // Kept out of untracked re-classification in resolveWindows() until they're either tracked
    // again (onWindowsAdded) or genuinely disappear from windowProvider()'s result.
    // Lifecycle callbacks also arrive while recording is stopped, when there is no refresh to
    // prune this set. Exclusion must not keep a removed window or its Activity alive until restart.
    @Suppress("UnsafeThirdPartyFunctionCall") // newSetFromMap receives an empty map.
    private val excludedDecorViews = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    init {
        currentActivity?.let {
            lifecycleCallback.setCurrentWindow(it)
            lifecycleCallback.registerFragmentLifecycleCallbacks(it)
        }
    }

    override fun registerCallbacks() {
        application.registerActivityLifecycleCallbacks(lifecycleCallback)
    }

    override fun unregisterCallbacks() {
        application.unregisterActivityLifecycleCallbacks(lifecycleCallback)
    }

    @Suppress("ThreadSafety") // Handler posts this block onto the main looper.
    override fun start() {
        uiHandler.post {
            isRunning = true
            refreshInterceptors()
            scheduleUntrackedWindowRefresh()
        }
    }

    @Suppress("ThreadSafety") // Handler posts this block onto the main looper.
    override fun stop() {
        uiHandler.post {
            isRunning = false
            uiHandler.removeCallbacks(untrackedWindowRefreshRunnable)
            pendingAttachmentListeners.keys.toList().forEach { view -> removeAttachmentListener(view) }
            interceptor.stop()
            touchInterceptor.stop()
            excludedDecorViews.clear()
        }
    }

    @MainThread
    override fun onWindowsAdded(windows: List<Window>) {
        for (window in windows) {
            val activity = window.context as? Activity
            // DialogFragment windows also arrive here; showing one does not raise its Activity.
            if (activity != null && activity.window === window) onActivityResumedStateChanged(activity, true)
        }
        windows.mapNotNull { it.peekDecorView() }.forEach { view -> excludedDecorViews -= view }
        refreshWindows()
    }

    @MainThread
    override fun onWindowsRemoved(windows: List<Window>) {
        for (window in windows) {
            val activity = window.context as? Activity
            if (activity != null && activity.window === window) onActivityResumedStateChanged(activity, false)
        }
        @Suppress("UnsafeThirdPartyFunctionCall") // mapNotNullTo never throws for a valid destination set
        windows.mapNotNullTo(excludedDecorViews) { it.peekDecorView() }
        refreshWindows()
    }

    @MainThread
    private fun refreshWindows() {
        if (isRunning) refreshInterceptors()
    }

    @MainThread
    private fun refreshInterceptors() {
        val trackedWindows = lifecycleCallback.getCurrentWindows()
        updatePendingAttachments(trackedWindows)
        val resolved = resolveWindows(trackedWindows)
        interceptor.intercept(resolved.decorViews)
        touchInterceptor.intercept(resolved.windows)
    }

    @MainThread
    private fun updatePendingAttachments(trackedWindows: List<Window>) {
        val detachedRoots = trackedWindows.mapNotNull { it.peekDecorView() }
            .filter { !isMainThreadWindow(it) && it.handler == null }.toSet()
        pendingAttachmentListeners.keys.filterNot { view ->
            view in detachedRoots
        }.forEach { view -> removeAttachmentListener(view) }
        @Suppress("UnsafeThirdPartyFunctionCall") // Snapshot iteration with a plain map membership check.
        detachedRoots.filterNot { view ->
            pendingAttachmentListeners.containsKey(view)
        }.forEach { view -> awaitAttachment(view) }
    }

    @MainThread
    @Suppress("ThreadSafety") // Unsupported owners post cleanup to main; main-owned attach callbacks run inline.
    private fun awaitAttachment(root: View) {
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                // Remove on the attaching thread before handing lifecycle state back to main.
                view.removeOnAttachStateChangeListener(this)
                if (isMainThreadWindow(view)) {
                    onTrackedRootAttached(view, this)
                } else {
                    uiHandler.post { onTrackedRootAttached(view, this) }
                }
            }

            override fun onViewDetachedFromWindow(view: View) = Unit
        }
        pendingAttachmentListeners[root] = listener
        root.addOnAttachStateChangeListener(listener)
    }

    @MainThread
    private fun onTrackedRootAttached(root: View, listener: View.OnAttachStateChangeListener) {
        // A callback queued before pause or stop must not replace a later registration.
        if (pendingAttachmentListeners[root] === listener) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable map supports removal of any key.
            pendingAttachmentListeners.remove(root)
            refreshWindows()
        }
    }

    @MainThread
    private fun removeAttachmentListener(root: View) {
        @Suppress("UnsafeThirdPartyFunctionCall") // Private mutable map supports removal of any key.
        val listener = pendingAttachmentListeners.remove(root)
        listener?.let { root.removeOnAttachStateChangeListener(it) }
    }

    /**
     * ActivityThread adds an activity's decor view to the window manager *after* dispatching
     * onActivityResumed, so at the moment this callback runs the window manager does not know about
     * the window yet and [windowProvider] alone reports nothing. The tracked windows are the
     * authoritative source for activity windows, admitted once attached to the main looper. A
     * detached tracked root triggers a refresh as soon as it attaches. The window manager contributes
     * windows no lifecycle callback reports, such as dialogs and popups. [windowFromDecorView] resolves those
     * untracked decor views back to a [Window], which touch interception needs but draw
     * interception does not.
     *
     * [excludedDecorViews] guards the opposite lag: a lifecycle-removed window (e.g. paused) can
     * still be attached to the window manager - persistently so in multi-window/split-screen -
     * so without this, [windowProvider] would keep reporting it and this would immediately
     * reclassify it as an untracked dialog instead of leaving it untracked entirely.
     */
    @MainThread
    private fun resolveWindows(trackedWindows: List<Window>): ResolvedWindows {
        // Handler ownership must be established before reflection, observers or window callbacks.
        // Detached activity roots stay tracked and refresh interception on attachment.
        val supportedTrackedWindows = trackedWindows.filter { window ->
            window.peekDecorView()?.let(isMainThreadWindow) == true
        }
        val trackedDecorViews = supportedTrackedWindows.mapNotNull { it.peekDecorView() }
        val allDecorViews = windowProvider()
        // Prune entries that have actually disappeared from the window manager - keeping them
        // around indefinitely would leak view references and could wrongly exclude an unrelated
        // future view, if the same identity were ever reused.
        excludedDecorViews.retainAll(allDecorViews.toSet())
        // Preserve global discovery order across both sources. Tracked roots missing from that
        // list are a fallback during attachment; lifecycle/WeakHashMap order must not reorder known roots.
        val fallbackDecorViews = trackedDecorViews.filterNot { it in allDecorViews }

        @Suppress("CouldBeSequence") // Preserve the eager order of window ownership and display checks.
        val orderedDecorViews = (fallbackDecorViews + allDecorViews).distinct()
            .filter { it in trackedDecorViews || it !in excludedDecorViews }
            .filter(isMainThreadWindow)
            // Traversal skips secondary displays, including their touch-privacy overrides.
            .filterNot { view -> viewUtilsInternal.isOnSecondaryDisplay(view) }
        val trackedByDecorView = supportedTrackedWindows.associateBy { it.peekDecorView() }
        val orderedWindows = orderedDecorViews.mapNotNull { root ->
            trackedByDecorView[root] ?: windowFromDecorView(root)
        }
        return ResolvedWindows(decorViews = orderedDecorViews, windows = orderedWindows)
    }

    // Kept as a single instance (rather than a fresh lambda per call) so stop() can cancel a
    // pending refresh via removeCallbacks; otherwise a stop/start before the delay elapses would
    // leave the old chain running alongside the new one, doubling window scans forever. Declared
    // as an object with an overridden run() (rather than a lambda) so run() can carry its own
    // @MainThread annotation, since it always executes as a Handler callback on the main looper.
    @Suppress("ObjectLiteralToLambda")
    private val untrackedWindowRefreshRunnable = object : Runnable {
        @MainThread
        override fun run() {
            if (isRunning) {
                refreshInterceptors()
                scheduleUntrackedWindowRefresh()
            }
        }
    }

    /**
     * A plain Dialog or PopupWindow is neither an activity nor a DialogFragment, so nothing calls
     * [refreshWindows] when one is shown or dismissed while the host activity stays resumed.
     * Re-polling [windowProvider] on a fixed cadence is what still picks those up, bounding how
     * long such a window can be missing from (or stale in) the intercepted set.
     */
    @Suppress("ThreadSafety") // Handler posts this block onto the main looper.
    @MainThread
    private fun scheduleUntrackedWindowRefresh() {
        uiHandler.postDelayed(untrackedWindowRefreshRunnable, UNTRACKED_WINDOW_REFRESH_INTERVAL_MS)
    }

    private data class ResolvedWindows(val decorViews: List<View>, val windows: List<Window>)

    private companion object {
        const val UNTRACKED_WINDOW_REFRESH_INTERVAL_MS = 1_000L
    }
}
