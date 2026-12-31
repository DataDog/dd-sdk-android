/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Rect
import android.os.IBinder
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.internal.utils.densityNormalized
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.internal.TouchPrivacyManager
import com.datadog.android.sessionreplay.internal.putTouchOverrideArea
import com.datadog.android.sessionreplay.internal.utils.MiscUtils
import com.datadog.android.sessionreplay.utils.DefaultViewIdentifierResolver
import com.datadog.android.sessionreplay.utils.ViewIdentifierResolver
import java.lang.ref.WeakReference

private const val TYPE_MEDIA_OVERLAY = WindowManager.LayoutParams.FIRST_SUB_WINDOW + 4
private const val TYPE_ABOVE_SUB_PANEL = WindowManager.LayoutParams.FIRST_SUB_WINDOW + 5
private const val MEDIA_SUBLAYER = -2
private const val ABOVE_SUB_PANEL_SUBLAYER = 3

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
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT,
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND
) : CapturedSnapshotProducer {
    private var retainedIdentityFactory: DefaultCapturedIdentityFactory? = null

    @MainThread
    @Suppress("ReturnCount")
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
        val windows = resolveWindowOrder(windowSnapshot.windows, context) ?: return null
        if (windows.isEmpty()) {
            if (context.shouldContinue() && windowSource.isCurrent(windowSnapshot)) {
                windowSource.clearTouchPrivacy()
                touchPrivacyManager.replaceCurrentTouchOverrideAreas(emptyMap())
            }
            return null
        }
        val paintWindows = resolveWindowFamilyOrder(windows, context) ?: return null
        val identityFactory = identityFactoryFor(rumViewScope.scope)
        val copies = WindowCopies(identityFactory)
        for (window in paintWindows) {
            if (!copies.copy(window, rumViewScope, windowSnapshot, context)) return null
        }
        val snapshot = copies.snapshot(windows, paintWindows, rumViewScope, windowSnapshot.version, context)
            ?: return null
        if (!canContinueCapture(context, rumViewScope, windowSnapshot)) return null
        if (windows.any { !isMainThreadWindow(it) }) return null
        // Only a complete copy publishes touch overrides; abandoned copies leave no staging state.
        val touchOverrideAreas = copies.touchOverrideAreas
        windowSource.publishTouchPrivacy(
            windowSnapshot,
            copies.roots,
            rumViewScope.scope,
            copies.touchOverridesByWindow
        ) {
            touchPrivacyManager.replaceCurrentTouchOverrideAreas(touchOverrideAreas)
        }
        // With every window filtered out there is nothing to record.
        return snapshot.takeIf { copies.windows.isNotEmpty() }
    }

    private fun identityFactoryFor(scope: RumViewIdentityScope): DefaultCapturedIdentityFactory {
        val factory = retainedIdentityFactory?.takeIf { it.scope == scope }
            ?: DefaultCapturedIdentityFactory(scope).also { retainedIdentityFactory = it }
        factory.beginCapture()
        return factory
    }

    @Suppress("ReturnCount") // Fast path and cooperative expiry discard unfinished ordering.
    private fun resolveWindowOrder(roots: List<View>, context: CaptureGenerationContext): List<View>? {
        @Suppress("UnsafeThirdPartyFunctionCall") // Owned destination; the UI-owner predicate is unchanged.
        val windows = roots.filterTo(mutableListOf(), isMainThreadWindow)
        if (windows.size < 2) return windows
        for (index in windows.indices) {
            if (!context.shouldContinue()) return null
            val root = windows[index]
            val parameters = root.layoutParams as? WindowManager.LayoutParams
            val token = parameters?.token
            if (parameters?.type != WindowManager.LayoutParams.TYPE_BASE_APPLICATION || token == null) continue
            for (previousIndex in 0 until index) {
                if (!context.shouldContinue()) return null
                val previous = windows[previousIndex].layoutParams as? WindowManager.LayoutParams
                if (isAboveBaseApplication(previous, token)) {
                    // Android places a base activity below same-token dialogs, even when it was added later.
                    windows.removeAt(index)
                    @Suppress("UnsafeThirdPartyFunctionCall") // Owned list; insertion precedes the removed index.
                    windows.add(previousIndex, root)
                    break
                }
            }
        }
        return windows.takeIf { context.shouldContinue() }
    }

    private fun isAboveBaseApplication(
        parameters: WindowManager.LayoutParams?,
        applicationToken: IBinder
    ): Boolean = parameters != null &&
        parameters.type >= WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW &&
        parameters.type <= WindowManager.LayoutParams.LAST_APPLICATION_WINDOW &&
        parameters.type != WindowManager.LayoutParams.TYPE_BASE_APPLICATION &&
        parameters.token == applicationToken

    @Suppress("ReturnCount") // Expiry discards unfinished dim ownership before further window reads.
    private fun resolveWindowDimming(
        windows: MutableList<CapturedNativeWindow>,
        roots: List<View>,
        context: CaptureGenerationContext
    ): List<CapturedNativeWindow>? {
        if (!context.shouldContinue()) return null
        if (windows.size < 2 || !windows.any { it.dimAmount > 0.0 }) return windows
        // Application tokens and unresolved parent-window tokens belong to separate ownership namespaces.
        val dimmedApplications = mutableSetOf<IBinder>()
        val dimmedParents = lazy(LazyThreadSafetyMode.NONE) { mutableSetOf<IBinder>() }
        for (index in windows.indices.reversed()) {
            if (!context.shouldContinue()) return null
            val parameters = resolveDimmingParameters(roots[index])
            val token = parameters?.token
            if (parameters != null && token != null) {
                val applicationToken = resolveApplicationOwner(parameters, roots, context, expectedToken = null)
                if (!context.shouldContinue()) return null
                val owners = if (applicationToken != null) dimmedApplications else dimmedParents.value
                val alreadyDimmed = !owners.add(applicationToken ?: token)
                if (alreadyDimmed) windows[index] = windows[index].copy(dimAmount = 0.0)
            }
        }
        return windows.takeIf { context.shouldContinue() }
    }

    private fun resolveDimmingParameters(root: View): WindowManager.LayoutParams? {
        val parameters = root.layoutParams as? WindowManager.LayoutParams ?: return null
        val supportedOwner = isSubwindow(parameters) ||
            (
                parameters.type >= WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW &&
                    parameters.type <= WindowManager.LayoutParams.LAST_APPLICATION_WINDOW
                )
        return if (supportedOwner && parameters.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
            parameters
        } else {
            null
        }
    }

    @Suppress("ReturnCount") // Unknown or mixed owners retain the existing first-window fallback.
    private fun resolveDimBounds(
        windows: List<CapturedNativeWindow>,
        roots: List<View>,
        context: CaptureGenerationContext
    ): CapturedBounds? {
        if (!context.shouldContinue() || windows.size < 2 || !windows.any { it.dimAmount > 0.0 }) return null
        var applicationToken: IBinder? = null
        var bounds: CoverageRectangle? = null
        for (index in windows.indices) {
            if (!context.shouldContinue()) return null
            val parameters = roots[index].layoutParams as? WindowManager.LayoutParams ?: return null
            if (!WindowDimming.isNonDimmingSubwindow(parameters)) {
                applicationToken = resolveApplicationOwner(parameters, roots, context, applicationToken) ?: return null
                // Attached roots do not expand their parent's native task dim region.
                if (!isSubwindow(parameters)) {
                    bounds = WindowDimming.unionWindowBounds(bounds, windows[index]) ?: return null
                }
            }
        }
        return bounds?.let {
            CapturedBounds(it.left, it.top, it.right - it.left, it.bottom - it.top)
        }
    }

    private fun resolveApplicationOwner(
        parameters: WindowManager.LayoutParams,
        roots: List<View>,
        context: CaptureGenerationContext,
        expectedToken: IBinder?
    ): IBinder? {
        val owner = WindowDimming.resolveOwnerParameters(parameters, roots, context) ?: return null
        val token = WindowDimming.resolveApplicationToken(owner)
        return if (expectedToken == null || expectedToken == token) token else null
    }

    private fun canContinueCapture(
        context: CaptureGenerationContext,
        rumViewScope: CapturedRumViewScope,
        windowSnapshot: ActiveWindowSource.Snapshot
    ): Boolean = context.shouldContinue() &&
        scopeProvider.currentScope()?.scope == rumViewScope.scope &&
        windowSource.isCurrent(windowSnapshot)

    private inner class WindowCopies(private val identityFactory: CapturedIdentityFactory) {
        val windows = mutableListOf<CapturedNativeWindow>()
        val roots = mutableListOf<View>()
        val touchOverrideAreas = mutableMapOf<Rect, TouchPrivacy>()
        val touchOverridesByWindow = mutableMapOf<View, Map<Rect, TouchPrivacy>>()
        val pendingPixelCaptures = mutableListOf<PendingPixelCapture>()

        @MainThread
        @Suppress("ReturnCount") // Discard expired copies before further framework reads.
        fun snapshot(
            originalOrder: List<View>,
            paintOrder: List<View>,
            scope: CapturedRumViewScope,
            version: Long,
            context: CaptureGenerationContext
        ): CapturedNativeSnapshot? {
            val dimmedWindows = resolveWindowDimming(windows, roots, context) ?: return null

            @Suppress("UnsafeThirdPartyFunctionCall") // The original window list is non-empty.
            val viewport = resolveViewportSize(originalOrder.first())
            val dimBounds = resolveDimBounds(dimmedWindows, roots, context)
            val taskDimming = captureTaskDimming(windows, roots, version, context)
            if (!context.shouldContinue()) return null
            return CapturedNativeSnapshot(
                timeProvider.getDeviceTimestampMillis() + scope.viewTimeOffsetMs,
                scope.scope,
                dimmedWindows,
                viewport,
                pendingPixelCaptures,
                identityFactory,
                dimBounds = dimBounds ?: resolveFallbackDimBounds(originalOrder, paintOrder, roots, windows, context),
                prepareDimming = taskDimming?.prepare
            )
        }

        @MainThread
        fun copy(
            window: View,
            scope: CapturedRumViewScope,
            snapshot: ActiveWindowSource.Snapshot,
            context: CaptureGenerationContext
        ): Boolean {
            if (!canContinueCapture(context, scope, snapshot) || !isMainThreadWindow(window)) return false
            val identity = identityFactory.window(viewIdentifierResolver.resolveViewId(window).toString())
            return when (val result = traversal.traverseWindow(window, identity, identityFactory, context)) {
                is WindowCopyResult.Present -> {
                    windows += result.window
                    roots += window
                    pendingPixelCaptures += result.window.pendingPixelCaptures
                    result.touchOverrideAreas.forEach { (bounds, privacy) ->
                        touchOverrideAreas.putTouchOverrideArea(bounds, privacy)
                    }
                    touchOverridesByWindow[window] = result.touchOverrideAreas
                    true
                }
                WindowCopyResult.Filtered -> true
                WindowCopyResult.Aborted -> false
            }
        }
    }

    @Suppress("ReturnCount") // No Task work for a single owner; expiry abandons the metadata copy.
    @MainThread
    private fun captureTaskDimming(
        windows: List<CapturedNativeWindow>,
        roots: List<View>,
        version: Long,
        context: CaptureGenerationContext
    ): CapturedTaskDimming? {
        if (!windows.any { it.dimAmount > 0.0 }) return null
        val owners = mutableMapOf<IBinder, CapturedActivityOwner?>()
        val metadata = mutableListOf<CapturedDimOwner>()
        for (root in roots) {
            if (!context.shouldContinue()) return null
            val parameters = root.layoutParams as? WindowManager.LayoutParams
            val ownerParameters = parameters?.let { WindowDimming.resolveOwnerParameters(it, roots, context) }
            val token = ownerParameters?.let { WindowDimming.resolveApplicationToken(it) }
            if (!context.shouldContinue()) return null
            @Suppress("UnsafeThirdPartyFunctionCall") // Owned mutable map; Binder keys are framework tokens.
            val hasOwner = owners.containsKey(token)
            if (token != null && !hasOwner) owners[token] = captureActivityOwner(token, roots, context)
            metadata += CapturedDimOwner(
                token,
                parameters != null && !isSubwindow(parameters),
                parameters != null && WindowDimming.isNonDimmingSubwindow(parameters),
                parameters != null && parameters.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0,
                isActivityWindow = ownerParameters?.let { WindowDimming.isApplicationWindow(it.type) } == true,
                isApplicationOverlay = buildSdkVersionProvider.isAtLeastO &&
                    ownerParameters?.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            )
        }
        return CapturedTaskDimming(metadata, owners, windowSource, version, buildSdkVersionProvider)
    }

    @MainThread
    private fun captureActivityOwner(
        token: IBinder,
        roots: List<View>,
        context: CaptureGenerationContext
    ): CapturedActivityOwner? {
        val activity = roots.firstNotNullOfOrNull { candidate ->
            if (!context.shouldContinue()) {
                null
            } else {
                val parameters = candidate.layoutParams as? WindowManager.LayoutParams
                if (parameters?.let { WindowDimming.resolveApplicationToken(it) } == token) {
                    candidate.context?.let { ActivityOwnerContext.findActivity(it, token, context) }
                } else {
                    null
                }
            }
        } ?: return null
        val configuration = try {
            Configuration(activity.resources.configuration)
        } catch (_: NullPointerException) {
            null
        }
        return if (!context.shouldContinue() || configuration == null) {
            null
        } else {
            val multiWindow = buildSdkVersionProvider.isAtLeastN && activity.isInMultiWindowMode()
            // Embedded panes may own independent dimmers. ON_TASK remains a conservative over-dim limitation.
            val independent = buildSdkVersionProvider.isAtLeastS && multiWindow
            if (!context.shouldContinue()) {
                null
            } else {
                CapturedActivityOwner(
                    WeakReference(activity),
                    if (independent) {
                        false
                    } else {
                        windowSource.recordedActivityResumeState(activity)
                            ?: ActivityOwnerContext.isResumed(activity, internalLogger)
                    },
                    multiWindow,
                    independent,
                    configuration,
                    activity.isFinishing()
                )
            }
        }
    }
}

private class CapturedActivityOwner(
    val activity: WeakReference<Activity>,
    val isResumed: Boolean?,
    val multiWindow: Boolean,
    val independent: Boolean,
    val configuration: Configuration,
    val isFinishing: Boolean
) {
    // Closing Tasks can remain above resumed content until their native transition completes.
    fun sharesFullscreenStack(other: CapturedActivityOwner?): Boolean =
        !isFinishing && other?.isFinishing == false &&
            !multiWindow && !other.multiWindow && isResumed != null && other.isResumed != null
}

private class CapturedDimOwner(
    val token: IBinder?,
    val expandsBounds: Boolean,
    val ignoresBounds: Boolean,
    val requestsDim: Boolean,
    val isActivityWindow: Boolean,
    val isApplicationOverlay: Boolean
)

private object ActivityOwnerContext {
    // No public resume-state API exists for plain Activities. Those keep conservative per-Activity
    // dimming and discovery-order fallback until a real callback is observed; window focus and Task
    // component names cannot prove state.
    @MainThread
    @Suppress("TooGenericExceptionCaught") // LifecycleOwner may be implemented by the host application.
    fun isResumed(activity: Activity, internalLogger: InternalLogger): Boolean? = try {
        (activity as? LifecycleOwner)?.lifecycle?.currentState?.let { it == Lifecycle.State.RESUMED }
    } catch (e: Exception) {
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            { "Unable to read Activity lifecycle state for window ordering" },
            e,
            onlyOnce = true
        )
        null
    }

    fun findActivity(
        rootContext: Context,
        token: IBinder,
        context: CaptureGenerationContext
    ): Activity? {
        val direct = matchingActivity(rootContext, token, context)
        return if (direct != null || !context.shouldContinue()) {
            direct
        } else {
            // Activity decor wraps application context but delegates this service to its visual owner.
            val inflater = rootContext.getSystemService(Context.LAYOUT_INFLATER_SERVICE) as? LayoutInflater
            matchingActivity(inflater?.context, token, context)
        }
    }

    @Suppress("ReturnCount") // Stop between ContextWrapper reads; a matching Activity ends the search.
    private fun matchingActivity(
        rootContext: Context?,
        token: IBinder,
        context: CaptureGenerationContext
    ): Activity? {
        var current = rootContext
        while (current is ContextWrapper) {
            if (!context.shouldContinue()) return null
            if (current is Activity) {
                return if (current.window?.attributes?.token == token) current else null
            }
            current = current.baseContext
        }
        return null
    }
}

private object WindowDimming {
    @Suppress("ReturnCount") // Unresolved parents and expiry retain the conservative ownership fallback.
    fun resolveOwnerParameters(
        parameters: WindowManager.LayoutParams,
        roots: List<View>,
        context: CaptureGenerationContext
    ): WindowManager.LayoutParams? {
        if (!isSubwindow(parameters)) return parameters
        val parentIndex = resolveParentIndex(parameters, roots, context) ?: return null
        if (!context.shouldContinue()) return null
        return roots[parentIndex].layoutParams as? WindowManager.LayoutParams
    }

    fun isApplicationWindow(type: Int): Boolean =
        type in WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW..WindowManager.LayoutParams.LAST_APPLICATION_WINDOW

    fun resolveApplicationToken(parameters: WindowManager.LayoutParams): IBinder? =
        if (isApplicationWindow(parameters.type)) {
            parameters.token
        } else {
            null
        }

    fun isNonDimmingSubwindow(parameters: WindowManager.LayoutParams): Boolean =
        isSubwindow(parameters) && parameters.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND == 0

    @Suppress("ReturnCount") // Unknown or invalid copied geometry retains the per-owner fallback.
    fun resolveCopiedFullscreenBounds(
        snapshot: CapturedNativeSnapshot,
        shouldContinue: () -> Boolean
    ): CapturedBounds? {
        var right = snapshot.viewportSize.width.coerceAtLeast(0)
        var bottom = snapshot.viewportSize.height.coerceAtLeast(0)
        for (window in snapshot.windows) {
            if (!shouldContinue()) return null
            val rootBounds = window.views.firstOrNull()?.bounds ?: return null
            val rectangle = CoverageRectangle.from(rootBounds) ?: return null
            right = maxOf(right, rectangle.right)
            bottom = maxOf(bottom, rectangle.bottom)
        }
        return if (right > 0 && bottom > 0) CapturedBounds(0, 0, right, bottom) else null
    }

    fun unionWindowBounds(bounds: CoverageRectangle?, window: CapturedNativeWindow): CoverageRectangle? {
        val rootBounds = window.views.firstOrNull()?.bounds ?: return null
        return CoverageRectangle.from(rootBounds)?.let { bounds?.union(it) ?: it }
    }

    fun insertWindow(
        order: MutableList<Int>,
        index: Int,
        target: Int,
        current: Int,
        shouldContinue: () -> Boolean
    ): Boolean {
        if (target < index) {
            for (slot in index downTo target + 1) {
                if (!shouldContinue()) return false
                order[slot] = order[slot - 1]
            }
            order[target] = current
        }
        return true
    }

    fun suppressTaskDimming(
        windows: MutableList<CapturedNativeWindow>,
        order: List<Int>,
        metadata: List<CapturedDimOwner>,
        owners: Map<IBinder, CapturedActivityOwner?>,
        tasks: Map<IBinder, Int>,
        shouldContinue: () -> Boolean
    ): Boolean {
        val dimmedTasks = mutableSetOf<Int>()
        for (position in order.indices.reversed()) {
            if (!shouldContinue()) return false
            val index = order[position]
            val owner = metadata[index]
            val token = owner.token
            val task = token?.let { tasks[it] }
            // Only suppress dim across Activities when known resume state confirms Task ordering;
            // same-token dim requests are already deduplicated on the main thread.
            if (task != null && owner.requestsDim && owners[token]?.isResumed != null) {
                @Suppress("UnsafeThirdPartyFunctionCall") // Owned mutable set and non-null Int keys.
                val alreadyDimmed = !dimmedTasks.add(task)
                if (alreadyDimmed) windows[index] = windows[index].copy(dimAmount = 0.0)
            }
        }
        return true
    }
}

/** Only copied ownership, weak Activities and the versioned source cross the worker boundary. */
private class CapturedTaskDimming(
    private val metadata: List<CapturedDimOwner>,
    private val owners: Map<IBinder, CapturedActivityOwner?>,
    private val source: ActiveWindowSource,
    private val version: Long,
    private val buildSdkVersionProvider: BuildSdkVersionProvider
) {
    // Worker-confined: an observed mismatch invalidates this copy even if configuration later returns.
    private var configurationChanged = false

    @Suppress("ThreadSafety") // Invoked only by prepareForConstruction on the existing construction worker.
    val prepare: (CapturedNativeSnapshot, CaptureGenerationContext) -> CapturedNativeSnapshot? =
        { snapshot, context ->
            val prepared = resolve(snapshot, context)
            if (configurationChanged) context.requestRecapture()
            prepared
        }

    @WorkerThread
    @Suppress("ReturnCount") // Incomplete Task metadata or ordering abandons this generation.
    private fun resolve(
        snapshot: CapturedNativeSnapshot,
        context: CaptureGenerationContext
    ): CapturedNativeSnapshot? {
        if (!hasCurrentConfigurations(context)) return null
        val tasks = resolveTasks(context) ?: return null
        val order = sortWindowOrder(snapshot.windows.size, tasks, context) ?: return null
        val windows = snapshot.windows.toMutableList()
        val suppressed = WindowDimming.suppressTaskDimming(windows, order, metadata, owners, tasks) {
            canContinue(context)
        }
        if (!suppressed || !resolveOwnerDimming(windows, tasks, snapshot, context)) return null
        val bounds = if (windows.any { it.dimAmount > 0.0 }) {
            resolveBounds(snapshot.windows, tasks, context) ?: snapshot.dimBounds
        } else {
            null
        }
        if (!hasCurrentConfigurations(context)) return null
        return snapshot.copy(windows = order.map { windows[it] }, dimBounds = bounds, prepareDimming = null)
    }

    private fun resolveOwnerDimming(
        windows: MutableList<CapturedNativeWindow>,
        tasks: Map<IBinder, Int>,
        snapshot: CapturedNativeSnapshot,
        context: CaptureGenerationContext
    ): Boolean {
        val fullscreenBounds = if (buildSdkVersionProvider.isAtLeastS) {
            null
        } else {
            WindowDimming.resolveCopiedFullscreenBounds(snapshot) { canContinue(context) }
        }
        for (index in windows.indices) {
            if (!canContinue(context)) return false
            if (windows[index].dimAmount > 0.0) {
                val ownerBounds = resolveOwnerBounds(index, windows, tasks, fullscreenBounds, context)
                windows[index] = windows[index].copy(dimBounds = ownerBounds)
            }
        }
        return true
    }

    @Suppress("ReturnCount") // Check freshness before and after every optional Binder query.
    private fun resolveTasks(context: CaptureGenerationContext): Map<IBinder, Int>? {
        if (owners.size < 2) return emptyMap()
        val tasks = mutableMapOf<IBinder, Int>()
        for ((token, owner) in owners) {
            if (!canContinue(context)) return null
            val activity = if (owner?.independent == true) null else owner?.activity?.get()
            if (activity == null) continue
            val taskId = try {
                activity.getTaskId()
            } catch (_: RuntimeException) {
                // Task metadata is optional; retain token ownership if the service is unavailable.
                -1
            }
            if (!canContinue(context)) return null
            if (taskId >= 0) tasks[token] = taskId
        }
        return tasks
    }

    @Suppress("ReturnCount") // Expiry abandons the window order before construction.
    private fun sortWindowOrder(
        size: Int,
        tasks: Map<IBinder, Int>,
        context: CaptureGenerationContext
    ): List<Int>? {
        @Suppress("UnsafeThirdPartyFunctionCall") // Nonnegative copied list size.
        val order = MutableList(size) { it }

        @Suppress("UnsafeThirdPartyFunctionCall") // Owned metadata and a field comparison.
        val firstOverlay = metadata.indexOfFirst { it.isApplicationOverlay }
        if (firstOverlay >= 0) {
            // Keep app overlays above Activity windows without reordering the other windows.
            var destination = firstOverlay
            for (index in firstOverlay until size) {
                if (!canContinue(context)) return null
                if (metadata[index].isActivityWindow) order[destination++] = index
            }
            for (index in firstOverlay until size) {
                if (!canContinue(context)) return null
                if (!metadata[index].isActivityWindow) order[destination++] = index
            }
        }
        for (index in order.indices) {
            if (!moveWindow(order, index, tasks, context)) return null
        }
        return order
    }

    @Suppress("ReturnCount") // Check expiry between bounded insertion steps; unknown Tasks keep their slots.
    private fun moveWindow(
        order: MutableList<Int>,
        index: Int,
        tasks: Map<IBinder, Int>,
        context: CaptureGenerationContext
    ): Boolean {
        if (!canContinue(context)) return false
        val current = order[index]
        val token = metadata[current].token ?: return true
        val task = tasks[token] ?: return true
        val owner = owners[token]
        val activityOrder = if (owner?.isResumed == true) 1 else 0
        var target = index
        for (previous in index - 1 downTo 0) {
            if (!canContinue(context)) return false
            val previousToken = metadata[order[previous]].token
            val previousTask = tasks[previousToken]
            if (previousTask == task ||
                (previousTask != null && owner?.sharesFullscreenStack(owners[previousToken]) == true)
            ) {
                val previousOrder = if (owners[previousToken]?.isResumed == true) 1 else 0
                if (previousOrder <= activityOrder) break
                target = previous
            }
        }
        return WindowDimming.insertWindow(order, index, target, current) { canContinue(context) }
    }

    @Suppress("ReturnCount") // Unknown owners keep the existing fallback; each union step checks expiry.
    private fun resolveOwnerBounds(
        ownerIndex: Int,
        windows: List<CapturedNativeWindow>,
        tasks: Map<IBinder, Int>,
        fullscreenBounds: CapturedBounds?,
        context: CaptureGenerationContext
    ): CapturedBounds? {
        val token = metadata[ownerIndex].token ?: return null
        val task = tasks[token]
        var bounds: CoverageRectangle? = null
        for (index in metadata.indices) {
            if (!canContinue(context)) return null
            val candidate = metadata[index]
            val sameOwner = if (task == null) candidate.token == token else tasks[candidate.token] == task
            if (sameOwner && candidate.expandsBounds) {
                bounds = WindowDimming.unionWindowBounds(bounds, windows[index]) ?: return null
            }
        }
        // Window frames, including inset-fitted frames, do not establish the native dim extent.
        val owner = owners[token]
        if (owner != null) {
            val container = resolveContainerBounds(owner, windows[ownerIndex].screenDensity, fullscreenBounds, context)
            if (container != null) return container
        }
        return bounds?.let { CapturedBounds(it.left, it.top, it.right - it.left, it.bottom - it.top) }
    }

    @Suppress("ReturnCount") // Unavailable public container metrics retain copied owner bounds.
    private fun resolveContainerBounds(
        owner: CapturedActivityOwner,
        density: Float,
        fullscreenBounds: CapturedBounds?,
        context: CaptureGenerationContext
    ): CapturedBounds? {
        if (!canContinue(context)) return null
        val activity = owner.activity.get() ?: return null
        if (!hasCurrentConfiguration(owner, activity)) return null
        // Through API 30, fullscreen metrics read live DisplayInfo before Resources may receive its configuration.
        if (!owner.multiWindow && !buildSdkVersionProvider.isAtLeastS) return fullscreenBounds
        // Public task-position metrics are unavailable here; retain copied owner bounds.
        if (!buildSdkVersionProvider.isAtLeastR) return null
        val rectangle = try {
            val manager = activity.windowManager
            val metrics = if (owner.multiWindow) manager.currentWindowMetrics else manager.maximumWindowMetrics
            metrics.bounds
        } catch (_: RuntimeException) {
            return null
        } finally {
            hasCurrentConfiguration(owner, activity)
        }
        if (!canContinue(context)) return null
        if (rectangle.width() <= 0 || rectangle.height() <= 0) return null
        return CapturedBounds(
            rectangle.left.toLong().densityNormalized(density),
            rectangle.top.toLong().densityNormalized(density),
            rectangle.width().toLong().densityNormalized(density),
            rectangle.height().toLong().densityNormalized(density)
        )
    }

    @Suppress("ReturnCount") // Mixed or unknown Task owners keep the original first-root fallback.
    private fun resolveBounds(
        windows: List<CapturedNativeWindow>,
        tasks: Map<IBinder, Int>,
        context: CaptureGenerationContext
    ): CapturedBounds? {
        var task: Int? = null
        var bounds: CoverageRectangle? = null
        for (index in metadata.indices) {
            if (!canContinue(context)) return null
            val owner = metadata[index]
            if (owner.ignoresBounds) continue
            val currentTask = owner.token?.let { tasks[it] } ?: return null
            if (task != null && task != currentTask) return null
            task = currentTask
            if (owner.expandsBounds) {
                val rootBounds = windows[index].views.firstOrNull()?.bounds ?: return null
                val rectangle = CoverageRectangle.from(rootBounds) ?: return null
                bounds = bounds?.union(rectangle) ?: rectangle
            }
        }
        return bounds?.let { CapturedBounds(it.left, it.top, it.right - it.left, it.bottom - it.top) }
    }

    @Suppress("ReturnCount") // Weak owners may disappear; a changed live owner invalidates the entire copy.
    private fun hasCurrentConfigurations(context: CaptureGenerationContext): Boolean {
        for (owner in owners.values) {
            if (!canContinue(context)) return false
            val activity = owner?.activity?.get() ?: continue
            if (!hasCurrentConfiguration(owner, activity)) return false
        }
        return canContinue(context)
    }

    private fun hasCurrentConfiguration(owner: CapturedActivityOwner, activity: Activity): Boolean {
        if (owner.configuration != activity.resources.configuration) configurationChanged = true
        return !configurationChanged
    }

    private fun canContinue(context: CaptureGenerationContext): Boolean =
        !configurationChanged && context.shouldContinue() && source.isCurrentVersion(version)
}

// Same window metrics as the legacy recorder, read from the first window's context like WindowsOnDrawListener.
private fun resolveWindowViewportSize(window: View): CapturedViewportSize {
    val screenBounds = MiscUtils.resolveSystemInformation(window.context).screenBounds
    return CapturedViewportSize(screenBounds.width, screenBounds.height)
}

private fun isSubwindow(parameters: WindowManager.LayoutParams?): Boolean = parameters != null &&
    parameters.type >= WindowManager.LayoutParams.FIRST_SUB_WINDOW &&
    parameters.type <= WindowManager.LayoutParams.LAST_SUB_WINDOW

@Suppress("ReturnCount") // Stop before another framework read when the generation expires.
private fun resolveParentIndex(
    parameters: WindowManager.LayoutParams?,
    roots: List<View>,
    context: CaptureGenerationContext
): Int? {
    val token = parameters?.token ?: return null
    for (index in roots.indices) {
        if (!context.shouldContinue()) return null
        if (roots[index].windowToken == token) return index
    }
    return null
}

private class WindowPlacement(
    val view: View,
    val discoveryIndex: Int,
    val familyIndex: Int,
    val sublayer: Int,
    val unresolvedParentToken: IBinder?
)

@Suppress("ReturnCount") // Cooperative expiry discards unfinished native window ordering.
private fun resolveWindowFamilyOrder(
    windows: List<View>,
    context: CaptureGenerationContext
): List<View>? {
    if (windows.size < 2 || containsSubwindows(windows, context) == false) return windows
    if (!context.shouldContinue()) return null
    val placements = mutableListOf<WindowPlacement>()
    for (index in windows.indices) {
        if (!context.shouldContinue()) return null
        val root = windows[index]
        val parameters = root.layoutParams as? WindowManager.LayoutParams
        val parentIndex = if (isSubwindow(parameters)) resolveParentIndex(parameters, windows, context) else index
        placements += WindowPlacement(
            root,
            index,
            parentIndex ?: index,
            subwindowLayer(parameters),
            if (parentIndex == null) parameters?.token else null
        )
    }
    if (!sortWindowFamilies(placements, context) || !sortUnknownSubwindows(placements, context)) return null
    val paintWindows = ArrayList<View>(placements.size)
    for (index in windows.indices) {
        if (!context.shouldContinue()) return null
        paintWindows += placements[index].view
    }
    return paintWindows
}

@Suppress("ReturnCount") // Check expiry between bounded insertion steps.
private fun sortWindowFamilies(
    placements: MutableList<WindowPlacement>,
    context: CaptureGenerationContext
): Boolean {
    for (index in 1 until placements.size) {
        if (!context.shouldContinue()) return false
        val placement = placements[index]
        var destination = index
        while (destination > 0 && isWindowBefore(placement, placements[destination - 1])) {
            if (!context.shouldContinue()) return false
            placements[destination] = placements[destination - 1]
            destination--
        }
        placements[destination] = placement
    }
    return true
}

@Suppress("ReturnCount") // Unknown-parent families use only their existing slots, with cooperative expiry.
private fun sortUnknownSubwindows(
    placements: MutableList<WindowPlacement>,
    context: CaptureGenerationContext
): Boolean {
    for (index in placements.indices) {
        if (!context.shouldContinue()) return false
        val token = placements[index].unresolvedParentToken ?: continue
        var selected = index
        for (candidate in index + 1 until placements.size) {
            if (!context.shouldContinue()) return false
            if (placements[candidate].unresolvedParentToken == token &&
                isSublayerBefore(placements[candidate], placements[selected])
            ) {
                selected = candidate
            }
        }
        val previous = placements[index]
        placements[index] = placements[selected]
        placements[selected] = previous
    }
    return true
}

private fun isWindowBefore(left: WindowPlacement, right: WindowPlacement): Boolean =
    if (left.familyIndex != right.familyIndex) {
        left.familyIndex < right.familyIndex
    } else {
        isSublayerBefore(left, right)
    }

private fun isSublayerBefore(left: WindowPlacement, right: WindowPlacement): Boolean =
    if (left.sublayer != right.sublayer) {
        left.sublayer < right.sublayer
    } else if (left.sublayer < 0) {
        // Android inserts equal negative sublayers below earlier siblings.
        left.discoveryIndex > right.discoveryIndex
    } else {
        left.discoveryIndex < right.discoveryIndex
    }

private fun subwindowLayer(parameters: WindowManager.LayoutParams?): Int {
    if (parameters == null || !isSubwindow(parameters)) return 0
    val type = parameters.type
    // Platform windows can report internal types omitted from the public SDK's WindowType list.
    val layer = when {
        type == WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA -> MEDIA_SUBLAYER
        type == TYPE_MEDIA_OVERLAY -> -1
        type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL ||
            type == WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG -> 1
        type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL -> 2
        type == TYPE_ABOVE_SUB_PANEL -> ABOVE_SUB_PANEL_SUBLAYER
        else -> 0
    }
    // Even an unknown zero-layer child is drawn above its parent.
    return if (layer >= 0) layer + 1 else layer
}

@Suppress("ReturnCount") // A nullable result distinguishes cooperative expiry from an app-only list.
private fun containsSubwindows(roots: List<View>, context: CaptureGenerationContext): Boolean? {
    for (root in roots) {
        if (!context.shouldContinue()) return null
        if (isSubwindow(root.layoutParams as? WindowManager.LayoutParams)) return true
    }
    return false
}

@Suppress("ReturnCount") // Preserve the old first-present fallback independently of native paint order.
private fun resolveFallbackDimBounds(
    originalOrder: List<View>,
    paintOrder: List<View>,
    capturedRoots: List<View>,
    windows: List<CapturedNativeWindow>,
    context: CaptureGenerationContext
): CapturedBounds? {
    if (originalOrder === paintOrder || !context.shouldContinue() || !windows.any { it.dimAmount > 0.0 }) return null
    for (root in originalOrder) {
        if (!context.shouldContinue()) return null
        for (index in capturedRoots.indices) {
            if (!context.shouldContinue()) return null
            if (capturedRoots[index] === root) {
                return if (index == 0) null else windows[index].views.firstOrNull()?.bounds
            }
        }
    }
    return null
}
