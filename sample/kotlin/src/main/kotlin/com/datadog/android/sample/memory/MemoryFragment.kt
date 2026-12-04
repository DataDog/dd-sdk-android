/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.sample.memory

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import androidx.fragment.app.Fragment
import com.datadog.android.sample.R
import timber.log.Timber
import java.lang.reflect.Method
import java.util.Locale

/**
 * Memory pressure playground. Every onTrimMemory callback logs a memory snapshot via Timber.
 *
 * Only `onTrimMemory source=system` lines prove the system really called the callback; the
 * simulate button logs `source=simulated`. System triggers: the "send app to background" button
 * or Home (TRIM_MEMORY_UI_HIDDEN), or `adb shell am send-trim-memory com.datadog.android.sample RUNNING_LOW`.
 * On API 34+ the system no longer delivers TRIM_MEMORY_RUNNING_* levels, so the allocation
 * scenario stops itself when system memory gets low instead of waiting for lmkd to kill the app.
 */
@Suppress("MagicNumber")
internal class MemoryFragment :
    Fragment(),
    View.OnClickListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val retainedChunks = mutableListOf<Bitmap>()
    private lateinit var statusView: TextView
    private lateinit var budgetView: TextView
    private lateinit var activityManager: ActivityManager

    // android.app.MemoryBudgetManager (API 37.2) is not in compileSdk 36, so it is resolved by reflection.
    private var budgetManager: Any? = null
    private var budgetGetters: List<Method> = emptyList()
    private var budgetLimitDisabled: Long? = null

    private val budgetRefresh = object : Runnable {
        override fun run() {
            budgetView.text = budgetText(separator = "\n")
            mainHandler.postDelayed(this, BUDGET_REFRESH_MS)
        }
    }

    private val allocationStep = object : Runnable {
        override fun run() {
            // Bitmap pixels live in native memory (API 26+), so this pressures the system without
            // hitting the Java heap limit. eraseColor touches every page so it is really committed.
            retainedChunks.add(createBitmap(CHUNK_WIDTH, CHUNK_HEIGHT).apply { eraseColor(Color.RED) })
            val retainedMb = retainedChunks.size * CHUNK_MB
            val memoryInfo = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
            if (memoryInfo.lowMemory || memoryInfo.availMem <= memoryInfo.threshold * LOW_MEMORY_MARGIN) {
                updateStatus("Memory pressure reached at $retainedMb MB retained, stopped allocating")
                logSnapshot(
                    "memory pressure reached, stopping before lmkd kill (no onTrimMemory delivered) " +
                        "retained=$retainedMb MB"
                )
                return
            }
            updateStatus("Allocating… retained $retainedMb MB, availMem ${memoryInfo.availMem.toMb()} MB")
            if (retainedMb % SNAPSHOT_EVERY_MB == 0) {
                logSnapshot("allocation step retained=$retainedMb MB")
            }
            mainHandler.postDelayed(this, ALLOCATION_DELAY_MS)
        }
    }

    private val trimCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            handleTrimMemory(level, source = "system")
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    // region Fragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appContext = requireContext().applicationContext
        activityManager = appContext.getSystemService(ActivityManager::class.java)
        appContext.registerComponentCallbacks(trimCallbacks)
        resolveMemoryBudgetManager(appContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val packageName = appContext.packageName
            Thread { logPreviousExits(packageName) }.start()
        }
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
        rootView.findViewById<View>(R.id.action_background).setOnClickListener(this)
        statusView = rootView.findViewById(R.id.memory_status)
        budgetView = rootView.findViewById(R.id.memory_budget)
        budgetView.text = budgetText(separator = "\n")
        return rootView
    }

    override fun onStart() {
        super.onStart()
        if (budgetManager != null) mainHandler.post(budgetRefresh)
    }

    override fun onStop() {
        mainHandler.removeCallbacks(budgetRefresh)
        super.onStop()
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
                handleTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL, source = "simulated")
            }
            R.id.action_background -> requireActivity().moveTaskToBack(true)
        }
    }

    // endregion

    // region Internal

    private fun handleTrimMemory(level: Int, source: String) {
        mainHandler.removeCallbacks(allocationStep)
        mainHandler.post { updateStatus("onTrimMemory(${levelName(level)}) received from $source, see logcat") }
        logSnapshot("onTrimMemory source=$source level=${levelName(level)}")
    }

    private fun releaseMemory() {
        mainHandler.removeCallbacks(allocationStep)
        retainedChunks.forEach { it.recycle() }
        retainedChunks.clear()
    }

    private fun updateStatus(text: String) {
        if (::statusView.isInitialized) statusView.text = text
    }

    private fun logSnapshot(label: String) {
        // Debug.getMemoryInfo can take tens of ms, keep it off the main thread.
        Thread { Timber.i("%s | %s", label, buildSnapshot()) }.start()
    }

    private fun resolveMemoryBudgetManager(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return
        try {
            val managerClass = Class.forName("android.app.MemoryBudgetManager")
            budgetGetters = BUDGET_PROPERTIES.map { managerClass.getMethod("get$it") }
            budgetLimitDisabled = try {
                managerClass.getField("LIMIT_IS_DISABLED").getLong(null)
            } catch (e: NoSuchFieldException) {
                Timber.w(e, "MemoryBudgetManager.LIMIT_IS_DISABLED not found, treating negative budgets as disabled")
                null
            }
            budgetManager = context.getSystemService(managerClass)
        } catch (e: ReflectiveOperationException) {
            Timber.i("MemoryBudgetManager unavailable: %s", e)
        }
    }

    private fun budgetText(separator: String): String {
        val manager = budgetManager ?: return "unavailable (requires Android 17 QPR2 / API 37.2)"
        return try {
            budgetGetters.indices.joinToString(separator) { i ->
                val bytes = budgetGetters[i].invoke(manager) as Long
                // Fallback when the constant could not be read: budgets are only negative when unset.
                val disabled = budgetLimitDisabled?.let { bytes == it } ?: (bytes < 0)
                val value = if (disabled) "disabled" else "${bytes.toMb()} MB ($bytes B)"
                "${BUDGET_PROPERTIES[i]}=$value"
            }
        } catch (e: ReflectiveOperationException) {
            "unavailable ($e)"
        }
    }

    private fun buildSnapshot(): String {
        val budget = if (budgetManager == null) "" else " | MemoryBudget " + budgetText(separator = " ")
        val memoryInfo = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
        val processInfo = ActivityManager.RunningAppProcessInfo()
            .also { ActivityManager.getMyMemoryState(it) }
        val runtime = Runtime.getRuntime()
        val debugInfo = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }

        return String.format(
            Locale.US,
            "MemoryInfo availMem=%dMB totalMem=%dMB threshold=%dMB lowMemory=%b | " +
                "MyMemoryState lastTrimLevel=%s importance=%d | " +
                "Runtime max=%dMB total=%dMB free=%dMB | " +
                "memoryClass=%dMB largeMemoryClass=%dMB isLowRamDevice=%b | " +
                "nativeHeapAllocated=%dMB | " +
                "Debug.MemoryInfo totalPss=%dKB java-heap=%sKB native-heap=%sKB graphics=%sKB total-pss=%sKB",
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
        ) + budget
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun logPreviousExits(packageName: String) {
        Timber.i("previous exit: isLowMemoryKillReportSupported=%b", ActivityManager.isLowMemoryKillReportSupported())
        activityManager.getHistoricalProcessExitReasons(packageName, 0, PREVIOUS_EXITS_COUNT)
            .filter {
                it.reason == ApplicationExitInfo.REASON_LOW_MEMORY ||
                    (
                        it.reason == ApplicationExitInfo.REASON_CRASH &&
                            it.description?.contains("OutOfMemory") == true
                        )
            }
            .forEach {
                Timber.i(
                    String.format(
                        Locale.US,
                        "previous exit: reason=%d timestamp=%d importance=%d pss=%dKB rss=%dKB description=%s",
                        it.reason,
                        it.timestamp,
                        it.importance,
                        it.pss,
                        it.rss,
                        it.description
                    )
                )
            }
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
        const val SNAPSHOT_EVERY_MB = 64
        const val ALLOCATION_DELAY_MS = 50L
        const val BYTES_IN_MB = 1024L * 1024L
        const val LOW_MEMORY_MARGIN = 1.5
        const val PREVIOUS_EXITS_COUNT = 5
        const val BUDGET_REFRESH_MS = 1000L
        val BUDGET_PROPERTIES = listOf(
            "ProcessCurrentUsageBytes",
            "PackageCurrentUsageBytes",
            "ProcessBudgetBytes",
            "PackageBudgetBytes"
        )
    }
}
