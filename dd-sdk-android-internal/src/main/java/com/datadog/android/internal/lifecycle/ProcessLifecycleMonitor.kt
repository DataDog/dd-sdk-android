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
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.internal.thread.isMainThread
import com.datadog.android.internal.utils.DDCoreStateHolder
import com.datadog.android.internal.utils.DDCoreSubscription
import java.lang.ref.WeakReference

/**
 * Monitors the app process lifecycle by tracking [android.app.Activity] starts and stops,
 * and delivers single process-level [Callback] events when the app enters or leaves the foreground.
 *
 * The tracker is shared by all SDK instances in the process.
 * [com.datadog.android.rum.DdRumContentProvider] installs it before `Application.onCreate()`,
 * so it observes every activity from the first one. A [Callback]
 * added later first receives the events that bring it to the current state of the process.
 * Each callback has its own Android lifecycle registration, so delivery keeps its registration order
 * relative to application callbacks and tracking strategies.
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

    private val subscriptions = DDCoreSubscription.create<Subscription>()

    // Only accessed on the main thread, where activity lifecycle callbacks are delivered.
    private val startedActivities = mutableListOf<WeakReference<Activity>>()
    private val resumedActivities = mutableListOf<WeakReference<Activity>>()
    private val stateHolder = DDCoreStateHolder.create<State, Subscription>(
        initialState = State.STOPPED,
        subscription = subscriptions,
        onStateChanged = { newState -> targetState = newState }
    )
    private var state: State
        get() = stateHolder.currentState
        set(value) {
            stateHolder.updateState(value)
        }

    /**
     * Adds a [Callback]. On the main thread, it first receives the events that bring it to the
     * current state of the process, then the events of every following transition.
     *
     * @param callback the callback to add
     */
    @AnyThread
    fun addCallback(callback: Callback) {
        val key = Any()
        val subscription = Subscription(callback, key)
        stateHolder.addListener(subscription)
        application.registerActivityLifecycleCallbacks(subscription)
        // Removal can race registration. A removed subscription must not remain registered on the app.
        if (!subscription.active) {
            stateHolder.removeListener(subscription)
            application.unregisterActivityLifecycleCallbacks(subscription)
        }
        val replay = Runnable {
            // A queued replay must not retain a removed subscription and its callback.
            findSubscription { it.key === key }?.let {
                @Suppress("ThreadSafety") // run on the main thread
                deliverState(it)
            }
        }
        if (isOnMainThread()) {
            replay.run()
        }
        // A subscription added during dispatch is absent from Android's current callback snapshot.
        // Reconcile after dispatch as well, in case the tracker had not seen that event at registration.
        postOnMainThread(replay)
    }

    /**
     * Removes a [Callback] added with [addCallback].
     *
     * @param callback the callback to remove
     */
    @AnyThread
    fun removeCallback(callback: Callback) {
        findSubscription { it.callback === callback }?.let {
            it.active = false
            stateHolder.removeListener(it)
            application.unregisterActivityLifecycleCallbacks(it)
        }
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityPaused(activity: Activity) {
        resumedActivities.removeActivity(activity)
        if (resumedActivities.isEmpty() && state == State.RESUMED) {
            state = State.STARTED
        }
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityStarted(activity: Activity) {
        startedActivities.addActivity(activity)
        if (state == State.STOPPED) {
            state = State.STARTED
        }
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityDestroyed(activity: Activity) {
        //  NO-OP
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
        //  NO-OP
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityStopped(activity: Activity) {
        startedActivities.removeActivity(activity)
        if (startedActivities.isEmpty() && state == State.STARTED) {
            state = State.STOPPED
        }
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        //  NO-OP
    }

    /** @inheritDoc */
    @MainThread
    override fun onActivityResumed(activity: Activity) {
        // A resume also establishes visibility when installation missed the start.
        startedActivities.addActivity(activity)
        resumedActivities.addActivity(activity)
        if (state != State.RESUMED) {
            state = State.RESUMED
        }
    }

    @MainThread
    private fun MutableList<WeakReference<Activity>>.addActivity(activity: Activity) {
        val useRefersTo = BuildSdkVersionProvider.DEFAULT.isAtLeastTiramisu
        for (index in lastIndex downTo 0) {
            val reference = this[index]
            if (useRefersTo) {
                if (reference.refersTo(activity)) return
                if (reference.refersTo(null)) removeAt(index)
            } else {
                val trackedActivity = reference.get()
                if (trackedActivity === activity) return
                if (trackedActivity == null) removeAt(index)
            }
        }
        add(WeakReference(activity))
    }

    @MainThread
    private fun MutableList<WeakReference<Activity>>.removeActivity(activity: Activity) {
        val useRefersTo = BuildSdkVersionProvider.DEFAULT.isAtLeastTiramisu
        for (index in lastIndex downTo 0) {
            val reference = this[index]
            val remove = if (useRefersTo) {
                reference.refersTo(activity) || reference.refersTo(null)
            } else {
                val trackedActivity = reference.get()
                trackedActivity == null || trackedActivity === activity
            }
            if (remove) removeAt(index)
        }
    }

    private fun findSubscription(predicate: (Subscription) -> Boolean): Subscription? {
        var found: Subscription? = null
        subscriptions.notifyListeners {
            if (found == null && active && predicate(this)) found = this
        }
        return found
    }

    @MainThread
    private fun deliverState(subscription: Subscription) {
        val callback = subscription.callback
        while (subscription.state != subscription.targetState) {
            when (subscription.state) {
                State.STOPPED -> {
                    subscription.state = State.STARTED
                    callback.onStarted()
                }

                State.STARTED -> if (subscription.targetState == State.RESUMED) {
                    subscription.state = State.RESUMED
                    callback.onResumed()
                } else {
                    subscription.state = State.STOPPED
                    callback.onStopped()
                }

                State.RESUMED -> {
                    subscription.state = State.STARTED
                    callback.onPaused()
                }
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

    private inner class Subscription(val callback: Callback, val key: Any) : Application.ActivityLifecycleCallbacks {
        @Volatile
        var active: Boolean = true

        @Volatile
        var targetState: State = State.STOPPED

        // The last state delivered to the callback, only accessed on the main thread.
        var state: State = State.STOPPED

        @MainThread
        override fun onActivityStarted(activity: Activity) = deliverCurrentState()

        @MainThread
        override fun onActivityResumed(activity: Activity) = deliverCurrentState()

        @MainThread
        override fun onActivityPaused(activity: Activity) = deliverCurrentState()

        @MainThread
        override fun onActivityStopped(activity: Activity) = deliverCurrentState()

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        @MainThread
        private fun deliverCurrentState() {
            if (active) {
                deliverState(this)
            }
        }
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
