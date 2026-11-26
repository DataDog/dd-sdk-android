/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.sample.memory

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.graphics.createBitmap
import androidx.fragment.app.Fragment
import com.datadog.android.sample.R
import timber.log.Timber
import java.util.Locale

/**
 * Memory pressure playground. Every onTrimMemory callback logs a memory snapshot via Timber.
 *
 * Other triggers: press Home (TRIM_MEMORY_UI_HIDDEN), or
 * `adb shell am send-trim-memory com.datadog.android.sample RUNNING_CRITICAL`.
 * On API 34+ the system no longer delivers TRIM_MEMORY_RUNNING_* levels, so the allocation
 * scenario may not trigger a callback there: use the simulate button or adb instead.
 */
@Suppress("MagicNumber")
internal class MemoryFragment :
    Fragment(),
    View.OnClickListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val retainedChunks = mutableListOf<Bitmap>()
    private lateinit var statusView: TextView

    private val allocationStep = object : Runnable {
        override fun run() {
            // Bitmap pixels live in native memory (API 26+), so this pressures the system without
            // hitting the Java heap limit. eraseColor touches every page so it is really committed.
            retainedChunks.add(createBitmap(CHUNK_WIDTH, CHUNK_HEIGHT).apply { eraseColor(Color.RED) })
            updateStatus("Allocating… retained ${retainedChunks.size * CHUNK_MB} MB")
            mainHandler.postDelayed(this, ALLOCATION_DELAY_MS)
        }
    }

    private val trimCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            handleTrimMemory(level)
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    // region Fragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requireContext().applicationContext.registerComponentCallbacks(trimCallbacks)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val rootView = inflater.inflate(R.layout.fragment_memory, container, false)
        rootView.findViewById<View>(R.id.action_allocate).setOnClickListener(this)
        rootView.findViewById<View>(R.id.action_release).setOnClickListener(this)
        rootView.findViewById<View>(R.id.action_simulate_trim).setOnClickListener(this)
        statusView = rootView.findViewById(R.id.memory_status)
        return rootView
    }

    override fun onDestroy() {
        requireContext().applicationContext.unregisterComponentCallbacks(trimCallbacks)
        releaseMemory()
        super.onDestroy()
    }

    // endregion

    // region View.OnClickListener

    override fun onClick(v: View) {
        when (v.id) {
            R.id.action_allocate -> {
                mainHandler.removeCallbacks(allocationStep)
                mainHandler.post(allocationStep)
            }
            R.id.action_release -> {
                releaseMemory()
                updateStatus("Released retained memory")
            }
            R.id.action_simulate_trim -> {
                @Suppress("DEPRECATION")
                handleTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            }
        }
    }

    // endregion

    // region Internal

    private fun handleTrimMemory(level: Int) {
        mainHandler.removeCallbacks(allocationStep)
        mainHandler.post { updateStatus("onTrimMemory(${levelName(level)}) received, see logcat") }
        val appContext = context?.applicationContext ?: return
        // Debug.getMemoryInfo can take tens of ms, keep it off the main thread.
        Thread { logMemorySnapshot(appContext, level) }.start()
    }

    private fun releaseMemory() {
        mainHandler.removeCallbacks(allocationStep)
        retainedChunks.forEach { it.recycle() }
        retainedChunks.clear()
    }

    private fun updateStatus(text: String) {
        if (::statusView.isInitialized) statusView.text = text
    }

    private fun logMemorySnapshot(context: Context, level: Int) {
        val activityManager = context.getSystemService(ActivityManager::class.java)
        val memoryInfo = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
        val processInfo = ActivityManager.RunningAppProcessInfo()
            .also { ActivityManager.getMyMemoryState(it) }
        val runtime = Runtime.getRuntime()
        val debugInfo = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }

        Timber.i(
            String.format(
                Locale.US,
                "onTrimMemory level=%s | " +
                    "MemoryInfo availMem=%dMB totalMem=%dMB threshold=%dMB lowMemory=%b | " +
                    "MyMemoryState lastTrimLevel=%s importance=%d | " +
                    "Runtime max=%dMB total=%dMB free=%dMB | " +
                    "memoryClass=%dMB largeMemoryClass=%dMB isLowRamDevice=%b | " +
                    "nativeHeapAllocated=%dMB | " +
                    "Debug.MemoryInfo totalPss=%dKB java-heap=%sKB native-heap=%sKB graphics=%sKB total-pss=%sKB",
                levelName(level),
                memoryInfo.availMem.toMb(),
                memoryInfo.totalMem.toMb(),
                memoryInfo.threshold.toMb(),
                memoryInfo.lowMemory,
                levelName(processInfo.lastTrimLevel),
                processInfo.importance,
                runtime.maxMemory().toMb(),
                runtime.totalMemory().toMb(),
                runtime.freeMemory().toMb(),
                activityManager.memoryClass,
                activityManager.largeMemoryClass,
                activityManager.isLowRamDevice,
                Debug.getNativeHeapAllocatedSize().toMb(),
                debugInfo.totalPss,
                debugInfo.getMemoryStat("summary.java-heap"),
                debugInfo.getMemoryStat("summary.native-heap"),
                debugInfo.getMemoryStat("summary.graphics"),
                debugInfo.getMemoryStat("summary.total-pss")
            )
        )
    }

    private fun Long.toMb(): Long = this / BYTES_IN_MB

    @Suppress("DEPRECATION")
    private fun levelName(level: Int): String = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "RUNNING_MODERATE"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "RUNNING_LOW"
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "RUNNING_CRITICAL"
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "UI_HIDDEN"
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "BACKGROUND"
        ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "MODERATE"
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "COMPLETE"
        else -> "UNKNOWN($level)"
    }

    // endregion

    private companion object {
        const val CHUNK_WIDTH = 2048
        const val CHUNK_HEIGHT = 1024
        const val CHUNK_MB = 8 // ARGB_8888: 2048 * 1024 * 4 bytes
        const val ALLOCATION_DELAY_MS = 50L
        const val BYTES_IN_MB = 1024L * 1024L
    }
}
