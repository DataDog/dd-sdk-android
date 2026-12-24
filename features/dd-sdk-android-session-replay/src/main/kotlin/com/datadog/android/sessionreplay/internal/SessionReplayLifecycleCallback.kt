/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal

import android.app.Activity
import android.os.Bundle
import android.view.Window
import androidx.annotation.MainThread
import androidx.fragment.app.FragmentActivity
import com.datadog.android.sessionreplay.internal.recorder.callback.OnWindowRefreshedCallback
import com.datadog.android.sessionreplay.internal.recorder.callback.RecorderFragmentLifecycleCallback
import java.util.WeakHashMap

internal class SessionReplayLifecycleCallback(
    private val onWindowRefreshedCallback: OnWindowRefreshedCallback
) : LifecycleCallback, OnWindowRefreshedCallback {

    internal val currentActiveWindows = WeakHashMap<Window, Any?>()

    private val fragmentLifecycleCallback = RecorderFragmentLifecycleCallback(this)
    private val registeredActivities = WeakHashMap<FragmentActivity, Any?>()

    fun setCurrentWindow(activity: Activity) {
        activity.window?.let {
            currentActiveWindows[it] = null
        }
    }

    fun registerFragmentLifecycleCallbacks(activity: Activity) {
        if (activity is FragmentActivity && !registeredActivities.containsKey(activity)) {
            // we need to register before the activity resumes to catch all the fragments
            // added even before the activity resumes
            activity.supportFragmentManager.registerFragmentLifecycleCallbacks(
                fragmentLifecycleCallback,
                true
            )
            registeredActivities[activity] = null
        }
    }

    @MainThread
    override fun unregisterFragmentLifecycleCallbacks() {
        registeredActivities.keys.forEach {
            it.supportFragmentManager.unregisterFragmentLifecycleCallbacks(fragmentLifecycleCallback)
        }
        registeredActivities.clear()
    }

    override fun onWindowsAdded(windows: List<Window>) {
        windows.forEach {
            currentActiveWindows[it] = null
        }
        onWindowRefreshedCallback.onWindowsAdded(windows)
    }

    override fun onWindowsRemoved(windows: List<Window>) {
        windows.forEach {
            currentActiveWindows.remove(it)
        }
        onWindowRefreshedCallback.onWindowsRemoved(windows)
    }

    override fun getCurrentWindows(): List<Window> {
        // Weak keys can disappear after size is read, invalidating toList()'s singleton fast path.
        @Suppress("UnsafeThirdPartyFunctionCall") // The destination is a local mutable list.
        return currentActiveWindows.keys.toCollection(ArrayList())
    }

    @MainThread
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        registerFragmentLifecycleCallbacks(activity)
    }

    @MainThread
    override fun onActivityStarted(activity: Activity) {
        // No Op
    }

    @MainThread
    override fun onActivityResumed(activity: Activity) {
        activity.window?.let {
            currentActiveWindows[it] = null
            onWindowRefreshedCallback.onWindowsAdded(listOf(it))
        }
    }

    @MainThread
    override fun onActivityPaused(activity: Activity) {
        activity.window?.let {
            currentActiveWindows.remove(it)
            onWindowRefreshedCallback.onWindowsRemoved(listOf(it))
        }
    }

    @MainThread
    override fun onActivityStopped(activity: Activity) {
        // No Op
    }

    @MainThread
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
        // No Op
    }

    @MainThread
    override fun onActivityDestroyed(activity: Activity) {
        // No Op
    }
}
