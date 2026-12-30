/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.lifecycle

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.AnyThread
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import com.datadog.android.internal.thread.isMainThread
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Monitors the app process lifecycle by tracking [android.app.Activity] starts and stops,
 * and delivers single process-level [Callback] events when the app enters or leaves the foreground.
 *
 * The tracker is shared by all SDK instances in the process with a single Android lifecycle
 * registration. [com.datadog.android.rum.DdRumContentProvider] installs it before
 * `Application.onCreate()`, so it observes every activity from the first one. A [Callback] added
 * later first receives the events that bring it to the current state of the process, then receives
 * subsequent transitions directly on the main thread in attachment order.
 *
 * When nothing installed the monitor that early (in a secondary process, or when the provider is
 * removed from the manifest), it cannot know about the activities started before it was installed.
 * It then ignores the pauses and stops it has no matching resume or start for, and it is exact again
 * once no activity is started.
 */
class ProcessLifecycleMonitor internal constructor(
    private val application: Application,
    private val postOnMainThread: (Runnable) -> Unit,
    private val isOnMainThread: () -> Boolean
) : Application.ActivityLifecycleCallbacks {

    private val lock = Any()
    private val activeEntries = mutableListOf<Entry>()

    // Main-thread-only: holds entries that have caught up and receive lifecycle notifications.
    private val attachedEntries = mutableListOf<Entry>()

    // Membership uses Activity equality. Only main-thread lifecycle callbacks access these sets.
    @Suppress("UnsafeThirdPartyFunctionCall") // map is initialized empty
    private val startedActivities = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    @Suppress("UnsafeThirdPartyFunctionCall") // map is initialized empty
    private val resumedActivities = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    private var state: State = State.STOPPED

    /**
     * Adds a [Callback]. On the main thread, it first receives the events that bring it to the
     * current state of the process, then the events of every following transition.
     *
     * @param callback the callback to add
     */
    @AnyThread
    fun addCallback(callback: Callback) {
        val entry = Entry(callback)
        synchronized(lock) {
            @Suppress("UnsafeThirdPartyFunctionCall")
            activeEntries.add(entry)
        }
        if (isOnMainThread()) {
            @Suppress("ThreadSafety", "ThreadConstraint") // guarded by isOnMainThread()
            attachOnMain(entry)
        } else {
            @Suppress("UnsafeThirdPartyFunctionCall")
            val entryRef = WeakReference(entry)
            postOnMainThread {
                entryRef.get()?.let {
                    @Suppress("ThreadSafety") // run on the main thread
                    attachOnMain(it)
                }
            }
        }
    }

    /**
     * Removes a [Callback] added with [addCallback].
     *
     * @param callback the callback to remove
     */
    @AnyThread
    fun removeCallback(callback: Callback) {
        val removed = synchronized(lock) {
            @Suppress("UnsafeThirdPartyFunctionCall")
            val index = activeEntries.indexOfFirst { it.callback === callback }
            if (index >= 0) {
                @Suppress("UnsafeThirdPartyFunctionCall")
                activeEntries.removeAt(index).also { it.active = false }
            } else {
                null
            }
        } ?: return

        if (isOnMainThread()) {
            @Suppress("UnsafeThirdPartyFunctionCall")
            attachedEntries.remove(removed)
        } else {
            @Suppress("UnsafeThirdPartyFunctionCall")
            val entryRef = WeakReference(removed)
            postOnMainThread {
                entryRef.get()?.let {
                    @Suppress("UnsafeThirdPartyFunctionCall")
                    attachedEntries.remove(it)
                }
            }
        }
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityPaused(activity: Activity) {
        resumedActivities.remove(activity)
        if (resumedActivities.isEmpty() && state == State.RESUMED) {
            state = State.STARTED
            notifyAttached { it.onPaused() }
        }
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityStarted(activity: Activity) {
        startedActivities.add(activity)
        if (state == State.STOPPED) {
            state = State.STARTED
            notifyAttached { it.onStarted() }
        }
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityDestroyed(activity: Activity) {
        // NO-OP
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
        // NO-OP
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityStopped(activity: Activity) {
        startedActivities.remove(activity)
        if (startedActivities.isEmpty() && state == State.STARTED) {
            state = State.STOPPED
            notifyAttached { it.onStopped() }
        }
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        // NO-OP
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityResumed(activity: Activity) {
        // A resume also establishes visibility when installation missed the start.
        startedActivities.add(activity)
        resumedActivities.add(activity)
        if (state == State.STOPPED) {
            state = State.STARTED
            notifyAttached { it.onStarted() }
        }
        if (state == State.STARTED) {
            state = State.RESUMED
            notifyAttached { it.onResumed() }
        }
    }

    @MainThread
    private fun attachOnMain(entry: Entry) {
        if (!entry.active) return
        @Suppress("UnsafeThirdPartyFunctionCall")
        attachedEntries.add(entry)
        if (state != State.STOPPED) {
            entry.callback.onStarted()
        }
        if (state == State.RESUMED && entry.active) {
            entry.callback.onResumed()
        }
    }

    @MainThread
    private fun notifyAttached(action: (Callback) -> Unit) {
        attachedEntries.toList().forEach { entry ->
            if (entry.active) {
                action(entry.callback)
            }
        }
    }

    /**
     * Receives process-level lifecycle events from [ProcessLifecycleMonitor], on the main thread.
     * Each method is called at most once per foreground/background transition,
     * regardless of how many activities are involved.
     */
    interface Callback {

        /** Called when the app process enters the foreground (first activity started). */
        fun onStarted()

        /** Called when the app process is fully resumed (first activity resumed). */
        fun onResumed()

        /** Called when the app process leaves the foreground (last activity stopped). */
        fun onStopped()

        /** Called when the app process is fully paused (last activity paused). */
        fun onPaused()
    }

    private enum class State {
        STOPPED,
        STARTED,
        RESUMED
    }

    private class Entry(val callback: Callback) {
        @Volatile
        var active: Boolean = true
    }

    /**
     * Gives access to the [ProcessLifecycleMonitor] of the process.
     */
    companion object {

        private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

        private var installedMonitor: ProcessLifecycleMonitor? = null

        /**
         * Returns the process tracker, installing it on [application] if needed.
         *
         * @param application the application of the process
         */
        @AnyThread
        fun getOrRegister(application: Application): ProcessLifecycleMonitor {
            return synchronized(this) {
                installedMonitor ?: ProcessLifecycleMonitor(
                    application,
                    postOnMainThread = { mainHandler.post(it) },
                    isOnMainThread = { isMainThread() }
                ).also {
                    application.registerActivityLifecycleCallbacks(it)
                    installedMonitor = it
                }
            }
        }

        @VisibleForTesting
        internal fun clearInstalledMonitor() {
            synchronized(this) {
                installedMonitor?.let { it.application.unregisterActivityLifecycleCallbacks(it) }
                installedMonitor = null
            }
        }
    }
}
