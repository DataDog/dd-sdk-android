/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import androidx.annotation.UiThread
import com.datadog.android.api.InternalLogger
import java.lang.ref.WeakReference

/**
 * Trims a [PainterBitmapSnapshotter] when the system runs low on memory. The application keeps the callbacks until
 * they are unregistered, so they only hold the snapshotter weakly and unregister themselves once it is collected.
 * The system calls them on the main thread.
 */
internal class SnapshotMemoryCallbacks(
    private val applicationContext: Context,
    private val snapshotter: WeakReference<PainterBitmapSnapshotter>,
    private val internalLogger: InternalLogger
) : ComponentCallbacks2 {

    @UiThread
    override fun onTrimMemory(level: Int) {
        val target = snapshotter.get()
        if (target == null) {
            applicationContext.unregisterComponentCallbacks(this)
            return
        }
        trim(target, level)
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @UiThread
    @Suppress("DEPRECATION")
    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    // The system calls this from the main thread of the application, so an exception here would crash it.
    @UiThread
    @Suppress("TooGenericExceptionCaught")
    private fun trim(target: PainterBitmapSnapshotter, level: Int) {
        try {
            target.trimMemory(level)
        } catch (e: Exception) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { "Failed to trim the Compose painter snapshots" },
                e,
                onlyOnce = true
            )
        }
    }
}
