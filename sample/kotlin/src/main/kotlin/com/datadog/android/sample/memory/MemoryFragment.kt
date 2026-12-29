/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.sample.memory

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.MemoryBudgetManager
import android.content.Context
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
import java.util.Locale

/**
 * Memory pressure playground for allocating memory and exercising
 * [MemoryBudgetManager.registerProcessOverBudgetListener] callbacks on API 37.2+.
 *
 * Allocation stops itself when system memory gets low instead of waiting for lmkd to kill the app,
 * and memory snapshots are logged via Timber.
 */
@Suppress("MagicNumber")
internal class MemoryFragment :
    Fragment(),
    View.OnClickListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val retainedChunks = mutableListOf<Bitmap>()
    private var statusView: TextView? = null
    private lateinit var budgetView: TextView
    private lateinit var activityManager: ActivityManager

    private var budgetBackend: MemoryBudgetBackend? = null
    private var overBudgetScenarioActive = false

    private val budgetRefresh = object : Runnable {
        override fun run() {
            budgetView.text = budgetBackend?.budgetText(separator = "\n") ?: UNAVAILABLE_BUDGET_TEXT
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
                statusView?.text = context?.getString(R.string.memory_status_pressure_reached, retainedMb)
                logSnapshot("memory pressure reached, stopping before lmkd kill retained=$retainedMb MB")
                return
            }
            statusView?.text = context?.getString(
                R.string.memory_status_allocating,
                retainedMb,
                memoryInfo.availMem.toMb()
            )
            if (retainedMb % SNAPSHOT_EVERY_MB == 0) {
                logSnapshot("allocation step retained=$retainedMb MB")
            }
            mainHandler.postDelayed(this, ALLOCATION_DELAY_MS)
        }
    }

    private val overBudgetAllocationStep = Runnable {
        if (overBudgetScenarioActive) {
            val backend = budgetBackend
            val processBudgetBytes = backend?.getProcessBudgetBytes()
            val preMemoryInfo = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
            when {
                backend == null -> {
                    stopOverBudgetAllocation()
                    statusView?.text = UNAVAILABLE_STATUS_TEXT
                }
                processBudgetBytes == null -> {
                    stopOverBudgetAllocation()
                    statusView?.text = READ_BUDGET_ERROR
                }
                backend.isBudgetDisabled(processBudgetBytes) -> {
                    stopOverBudgetAllocation()
                    statusView?.text = context?.getString(R.string.memory_status_budget_disabled)
                    logSnapshot("over-budget allocation stopped: process budget became disabled")
                }
                isBelowSafeMemoryMargin(preMemoryInfo) -> {
                    stopOverBudgetAllocationOnLowMemory(processBudgetBytes, backend.getProcessCurrentUsageBytes())
                }
                else -> allocateOverBudgetChunk(backend, processBudgetBytes)
            }
        }
    }

    // region Fragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appContext = requireContext().applicationContext
        activityManager = appContext.getSystemService(ActivityManager::class.java)
        budgetBackend = resolveMemoryBudgetBackend(appContext) { budgetBytes ->
            handleProcessOverBudget(budgetBytes)
        }
        budgetBackend?.registerListener()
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
        rootView.findViewById<View>(R.id.action_over_budget).setOnClickListener(this)
        rootView.findViewById<View>(R.id.action_release).setOnClickListener(this)
        statusView = rootView.findViewById(R.id.memory_status)
        budgetView = rootView.findViewById(R.id.memory_budget)
        budgetView.text = budgetBackend?.budgetText(separator = "\n") ?: UNAVAILABLE_BUDGET_TEXT
        return rootView
    }

    override fun onStart() {
        super.onStart()
        if (budgetBackend != null) mainHandler.post(budgetRefresh)
    }

    override fun onStop() {
        mainHandler.removeCallbacks(budgetRefresh)
        super.onStop()
    }

    override fun onDestroy() {
        budgetBackend?.unregisterListener()
        releaseMemory()
        super.onDestroy()
    }

    // endregion

    // region View.OnClickListener

    override fun onClick(v: View) {
        when (v.id) {
            R.id.action_allocate -> {
                mainHandler.removeCallbacks(allocationStep)
                stopOverBudgetAllocation()
                mainHandler.post(allocationStep)
            }
            R.id.action_over_budget -> startOverBudgetScenario()
            R.id.action_release -> {
                releaseMemory()
                statusView?.text = context?.getString(R.string.memory_status_released)
            }
        }
    }

    // endregion

    // region Internal

    private fun handleProcessOverBudget(budgetBytes: Long) {
        val handleOnMain = {
            val runIdToRestore = budgetBackend?.activeTemporaryBudgetRunId
            stopOverBudgetAllocation(restoreTemporaryBudget = false)
            val retainedMb = retainedChunks.size * CHUNK_MB
            val budgetDetail = if (budgetBytes >= 0) "${budgetBytes.toMb()} MB ($budgetBytes B)" else "$budgetBytes"
            statusView?.text = context?.getString(R.string.memory_status_over_budget_received, budgetDetail, retainedMb)
            Thread {
                try {
                    Timber.i(
                        "onOverBudget source=system budget=%s retained=%d MB | %s",
                        budgetDetail,
                        retainedMb,
                        buildSnapshot()
                    )
                } finally {
                    if (runIdToRestore != null) {
                        mainHandler.post {
                            budgetBackend?.restoreTemporaryProcessBudget(expectedRunId = runIdToRestore)
                        }
                    }
                }
            }.start()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            handleOnMain()
        } else {
            mainHandler.post(handleOnMain)
        }
    }

    private fun startOverBudgetScenario() {
        mainHandler.removeCallbacks(allocationStep)
        stopOverBudgetAllocation()
        val backend = budgetBackend
        val processBudgetBytes = if (backend != null && backend.isListenerRegistered) {
            backend.getProcessBudgetBytes()
        } else {
            null
        }
        when {
            backend == null -> {
                statusView?.text = UNAVAILABLE_STATUS_TEXT
            }
            !backend.isListenerRegistered -> {
                statusView?.text = context?.getString(R.string.memory_status_listener_not_registered)
            }
            processBudgetBytes == null -> {
                statusView?.text = context?.getString(R.string.memory_status_budget_read_error)
            }
            backend.isBudgetDisabled(processBudgetBytes) -> {
                statusView?.text = context?.getString(R.string.memory_status_budget_disabled_detail)
                logSnapshot("over-budget scenario skipped: process memory budget is disabled")
            }
            else -> {
                val memoryInfo = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
                val safeHeadroomBytes = (memoryInfo.availMem - (memoryInfo.threshold * LOW_MEMORY_MARGIN).toLong())
                    .coerceAtLeast(0L)
                backend.maybeLowerUnreachableProcessBudget(processBudgetBytes, safeHeadroomBytes)
                overBudgetScenarioActive = true
                mainHandler.post(overBudgetAllocationStep)
            }
        }
    }

    private fun allocateOverBudgetChunk(backend: MemoryBudgetBackend, processBudgetBytes: Long) {
        retainedChunks.add(createBitmap(CHUNK_WIDTH, CHUNK_HEIGHT).apply { eraseColor(Color.RED) })
        val retainedMb = retainedChunks.size * CHUNK_MB
        val usageBytes = backend.getProcessCurrentUsageBytes()
        val memoryInfo = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
        if (!overBudgetScenarioActive) return
        if (isBelowSafeMemoryMargin(memoryInfo)) {
            stopOverBudgetAllocationOnLowMemory(processBudgetBytes, usageBytes)
            return
        }
        val usageText = usageBytes?.let { "${it.toMb()} MB" } ?: "?"
        statusView?.text = context?.getString(
            R.string.memory_status_allocating_over_budget,
            usageText,
            processBudgetBytes.toMb(),
            retainedMb,
            memoryInfo.availMem.toMb()
        )
        if (retainedMb % SNAPSHOT_EVERY_MB == 0) {
            logSnapshot(
                "over-budget allocation step retained=$retainedMb MB " +
                    "usage=$usageText budget=${processBudgetBytes.toMb()} MB"
            )
        }
        mainHandler.postDelayed(overBudgetAllocationStep, ALLOCATION_DELAY_MS)
    }

    private fun stopOverBudgetAllocationOnLowMemory(processBudgetBytes: Long, usageBytes: Long?) {
        stopOverBudgetAllocation()
        val retainedMb = retainedChunks.size * CHUNK_MB
        val usageText = usageBytes?.let { "${it.toMb()} MB" } ?: "unknown"
        statusView?.text = context?.getString(
            R.string.memory_status_low_memory_over_budget,
            retainedMb,
            usageText,
            processBudgetBytes.toMb()
        )
        logSnapshot(
            "over-budget allocation stopped on low system memory " +
                "retained=$retainedMb MB usage=$usageText budget=${processBudgetBytes.toMb()} MB"
        )
    }

    private fun stopOverBudgetAllocation(restoreTemporaryBudget: Boolean = true) {
        overBudgetScenarioActive = false
        mainHandler.removeCallbacks(overBudgetAllocationStep)
        if (restoreTemporaryBudget) {
            budgetBackend?.restoreTemporaryProcessBudget()
        }
    }

    private fun releaseMemory() {
        mainHandler.removeCallbacks(allocationStep)
        stopOverBudgetAllocation()
        retainedChunks.forEach { it.recycle() }
        retainedChunks.clear()
    }

    private fun logSnapshot(label: String) {
        // Debug.getMemoryInfo can take tens of ms, keep it off the main thread.
        Thread { Timber.i("%s | %s", label, buildSnapshot()) }.start()
    }

    private fun buildSnapshot(): String {
        val budget = budgetBackend?.let { " | MemoryBudget " + it.budgetText(separator = " ") }.orEmpty()
        val memoryInfo = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
        val processInfo = ActivityManager.RunningAppProcessInfo()
            .also { ActivityManager.getMyMemoryState(it) }
        val runtime = Runtime.getRuntime()
        val debugInfo = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }

        return String.format(
            Locale.US,
            "MemoryInfo availMem=%dMB totalMem=%dMB threshold=%dMB lowMemory=%b | " +
                "MyMemoryState importance=%d | " +
                "Runtime max=%dMB total=%dMB free=%dMB | " +
                "memoryClass=%dMB largeMemoryClass=%dMB isLowRamDevice=%b | " +
                "nativeHeapAllocated=%dMB | " +
                "Debug.MemoryInfo totalPss=%dKB java-heap=%sKB native-heap=%sKB graphics=%sKB total-pss=%sKB",
            memoryInfo.availMem.toMb(),
            memoryInfo.totalMem.toMb(),
            memoryInfo.threshold.toMb(),
            memoryInfo.lowMemory,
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
        Timber.i(
            "previous exit: isLowMemoryKillReportSupported=%b",
            ActivityManager.isLowMemoryKillReportSupported()
        )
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
                    "previous exit: reason=%d timestamp=%d importance=%d pss=%dKB rss=%dKB description=%s",
                    it.reason,
                    it.timestamp,
                    it.importance,
                    it.pss,
                    it.rss,
                    it.description
                )
            }
    }

    // endregion

    private interface MemoryBudgetBackend {
        val isListenerRegistered: Boolean
        val activeTemporaryBudgetRunId: Long?

        fun registerListener()

        fun unregisterListener()

        fun getProcessBudgetBytes(): Long?

        fun getProcessCurrentUsageBytes(): Long?

        fun isBudgetDisabled(bytes: Long): Boolean

        fun maybeLowerUnreachableProcessBudget(processBudgetBytes: Long, safeHeadroomBytes: Long)

        fun restoreTemporaryProcessBudget(expectedRunId: Long? = null)

        fun budgetText(separator: String): String
    }

    @RequiresApi(Build.VERSION_CODES_FULL.CINNAMON_BUN_2)
    private class Api372MemoryBudgetBackend private constructor(
        private val manager: MemoryBudgetManager,
        private val onOverBudget: (Long) -> Unit
    ) : MemoryBudgetBackend {

        private var listener: MemoryBudgetManager.OnOverBudgetListener? = null
        private var overBudgetRunId = 0L
        private var temporaryBudgetRunId: Long? = null
        private var originalProcessBudgetBytes: Long? = null

        override val isListenerRegistered: Boolean
            get() = listener != null

        override val activeTemporaryBudgetRunId: Long?
            get() = temporaryBudgetRunId

        override fun registerListener() {
            val overBudgetListener = MemoryBudgetManager.OnOverBudgetListener { budgetBytes ->
                onOverBudget(budgetBytes)
            }
            try {
                manager.registerProcessOverBudgetListener(Looper.getMainLooper(), overBudgetListener)
                listener = overBudgetListener
                Timber.i("Registered MemoryBudgetManager process over-budget listener")
            } catch (e: IllegalStateException) {
                Timber.w(e, "Failed to register MemoryBudgetManager process over-budget listener")
            } catch (e: SecurityException) {
                Timber.w(e, "Failed to register MemoryBudgetManager process over-budget listener")
            }
        }

        override fun unregisterListener() {
            val registeredListener = listener ?: return
            try {
                manager.unregisterProcessOverBudgetListener(registeredListener)
                Timber.i("Unregistered MemoryBudgetManager process over-budget listener")
            } catch (e: IllegalStateException) {
                Timber.w(e, "Failed to unregister MemoryBudgetManager process over-budget listener")
            } catch (e: SecurityException) {
                Timber.w(e, "Failed to unregister MemoryBudgetManager process over-budget listener")
            } finally {
                listener = null
            }
        }

        override fun getProcessBudgetBytes(): Long? {
            return try {
                manager.processBudgetBytes
            } catch (e: UnsupportedOperationException) {
                Timber.w(e, READ_BUDGET_ERROR)
                null
            } catch (e: SecurityException) {
                Timber.w(e, READ_BUDGET_ERROR)
                null
            }
        }

        override fun getProcessCurrentUsageBytes(): Long? {
            return try {
                manager.processCurrentUsageBytes
            } catch (e: UnsupportedOperationException) {
                Timber.w(e, READ_USAGE_ERROR)
                null
            } catch (e: SecurityException) {
                Timber.w(e, READ_USAGE_ERROR)
                null
            } catch (e: NumberFormatException) {
                Timber.w(e, READ_USAGE_ERROR)
                null
            }
        }

        override fun isBudgetDisabled(bytes: Long): Boolean = bytes == MemoryBudgetManager.LIMIT_IS_DISABLED

        override fun maybeLowerUnreachableProcessBudget(processBudgetBytes: Long, safeHeadroomBytes: Long) {
            val runId = ++overBudgetRunId
            val currentUsageBytes = getProcessCurrentUsageBytes() ?: return
            val neededBytes = (processBudgetBytes - currentUsageBytes).coerceAtLeast(0L)
            val targetBudgetBytes = (currentUsageBytes + TEMPORARY_BUDGET_HEADROOM_BYTES)
                .coerceAtMost(processBudgetBytes)
            if (neededBytes > safeHeadroomBytes &&
                targetBudgetBytes < processBudgetBytes &&
                setProcessBudgetBytes(targetBudgetBytes, logFailure = true)
            ) {
                temporaryBudgetRunId = runId
                originalProcessBudgetBytes = processBudgetBytes
                Timber.i(
                    "Temporarily lowered process budget from %d MB to %d MB " +
                        "(current usage %d MB, safe headroom %d MB)",
                    processBudgetBytes.toMb(),
                    targetBudgetBytes.toMb(),
                    currentUsageBytes.toMb(),
                    safeHeadroomBytes.toMb()
                )
            }
        }

        override fun restoreTemporaryProcessBudget(expectedRunId: Long?) {
            val activeRunId = temporaryBudgetRunId
            if (activeRunId != null && (expectedRunId == null || activeRunId == expectedRunId)) {
                val originalBytes = originalProcessBudgetBytes
                temporaryBudgetRunId = null
                originalProcessBudgetBytes = null
                if (originalBytes != null && setProcessBudgetBytes(originalBytes, logFailure = false)) {
                    Timber.i(
                        "Restored process memory budget to %d MB (%d B)",
                        originalBytes.toMb(),
                        originalBytes
                    )
                } else {
                    clearProcessBudgetSafe()
                }
            }
        }

        override fun budgetText(separator: String): String {
            return try {
                listOf(
                    "ProcessCurrentUsageBytes" to manager.processCurrentUsageBytes,
                    "PackageCurrentUsageBytes" to manager.packageCurrentUsageBytes,
                    "ProcessBudgetBytes" to manager.processBudgetBytes,
                    "PackageBudgetBytes" to manager.packageBudgetBytes
                ).joinToString(separator) { (name, bytes) ->
                    val value = if (isBudgetDisabled(bytes)) "disabled" else "${bytes.toMb()} MB ($bytes B)"
                    "$name=$value"
                }
            } catch (e: UnsupportedOperationException) {
                Timber.w(e, READ_BUDGET_VALUES_ERROR)
                String.format(Locale.US, UNAVAILABLE_BUDGET_FORMAT, e)
            } catch (e: SecurityException) {
                Timber.w(e, READ_BUDGET_VALUES_ERROR)
                String.format(Locale.US, UNAVAILABLE_BUDGET_FORMAT, e)
            } catch (e: NumberFormatException) {
                Timber.w(e, READ_BUDGET_VALUES_ERROR)
                String.format(Locale.US, UNAVAILABLE_BUDGET_FORMAT, e)
            }
        }

        private fun setProcessBudgetBytes(bytes: Long, logFailure: Boolean): Boolean {
            return try {
                manager.setProcessBudgetBytes(bytes)
                true
            } catch (e: IllegalArgumentException) {
                if (logFailure) Timber.w(e, SET_BUDGET_ERROR)
                false
            } catch (e: SecurityException) {
                if (logFailure) Timber.w(e, SET_BUDGET_ERROR)
                false
            } catch (e: UnsupportedOperationException) {
                if (logFailure) Timber.w(e, SET_BUDGET_ERROR)
                false
            }
        }

        private fun clearProcessBudgetSafe() {
            try {
                manager.clearProcessBudget()
                Timber.i("Restored default process memory budget via clearProcessBudget")
            } catch (e: IllegalArgumentException) {
                Timber.w(e, RESTORE_BUDGET_ERROR)
            } catch (e: SecurityException) {
                Timber.w(e, RESTORE_BUDGET_ERROR)
            } catch (e: UnsupportedOperationException) {
                Timber.w(e, RESTORE_BUDGET_ERROR)
            }
        }

        companion object {
            fun create(context: Context, onOverBudget: (Long) -> Unit): Api372MemoryBudgetBackend? {
                val manager = context.getSystemService(MemoryBudgetManager::class.java)
                return if (manager == null) {
                    Timber.i("MemoryBudgetManager unavailable")
                    null
                } else {
                    Api372MemoryBudgetBackend(manager, onOverBudget)
                }
            }
        }
    }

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
        const val CHUNK_BYTES = CHUNK_MB * BYTES_IN_MB
        const val TEMPORARY_BUDGET_HEADROOM_BYTES = 64L * BYTES_IN_MB
        const val UNAVAILABLE_BUDGET_TEXT = "unavailable (requires Android 17 QPR2 / API 37.2)"
        const val UNAVAILABLE_STATUS_TEXT = "MemoryBudgetManager unavailable (requires Android 17 QPR2 / API 37.2)"
        const val READ_BUDGET_ERROR = "Failed to read process memory budget"
        const val READ_USAGE_ERROR = "Failed to read process current memory usage"
        const val READ_BUDGET_VALUES_ERROR = "Failed to read memory budget values"
        const val UNAVAILABLE_BUDGET_FORMAT = "unavailable (%s)"
        const val SET_BUDGET_ERROR = "Failed to set process memory budget"
        const val RESTORE_BUDGET_ERROR = "Failed to restore process memory budget"

        fun resolveMemoryBudgetBackend(
            context: Context,
            onOverBudget: (Long) -> Unit
        ): MemoryBudgetBackend? {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
                Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2
            ) {
                Api372MemoryBudgetBackend.create(context, onOverBudget)
            } else {
                null
            }
        }

        fun isBelowSafeMemoryMargin(memoryInfo: ActivityManager.MemoryInfo): Boolean {
            return memoryInfo.lowMemory ||
                memoryInfo.availMem - CHUNK_BYTES <= memoryInfo.threshold * LOW_MEMORY_MARGIN
        }

        fun Long.toMb(): Long = this / BYTES_IN_MB
    }
}
