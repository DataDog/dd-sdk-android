/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.sample.crash

import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.appcompat.widget.AppCompatSpinner
import androidx.core.graphics.createBitmap
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.datadog.android.sample.R
import timber.log.Timber
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

@Suppress("MagicNumber", "TooManyFunctions")
internal class CrashFragment :
    Fragment(),
    View.OnClickListener {

    private lateinit var viewModel: CrashViewModel
    private lateinit var spinner: AppCompatSpinner
    private lateinit var oomScenarioSpinner: AppCompatSpinner
    private val mainThreadHandler = Handler(Looper.getMainLooper())

    // Each leak scenario retains its allocations in its own holder, so the holder
    // tops Perfetto's "Dominated Object Size" in the resulting heap dump.
    private val byteArrayLeakHolder = mutableListOf<ByteArray>()
    private val smallObjectsLeakHolder = mutableListOf<LeakedSmallObject>()
    private val mapCacheLeakHolder = mutableMapOf<String, ByteArray>()
    private val bitmapAccumulationHolder = mutableListOf<Bitmap>()
    private val bitmapJavaHeapPressureHolder = mutableListOf<ByteArray>()

    private val oomScenarioRunning = AtomicBoolean(false)

    // region Fragment

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val currentContext = context ?: return null

        val rootView = inflater.inflate(R.layout.fragment_crash, container, false)

        rootView.findViewById<View>(R.id.action_java_crash).setOnClickListener(this)
        rootView.findViewById<View>(R.id.action_ndk_crash).setOnClickListener(this)
        rootView.findViewById<View>(R.id.action_anr_cpu).setOnClickListener(this)
        rootView.findViewById<View>(R.id.action_anr_lock).setOnClickListener(this)
        rootView.findViewById<View>(R.id.action_anr_native_only).setOnClickListener(this)
        rootView.findViewById<View>(R.id.action_oom).setOnClickListener(this)

        spinner = rootView.findViewById(R.id.signal_type_spinner)
        val arrayAdapter = ArrayAdapter(
            currentContext,
            android.R.layout.simple_spinner_item,
            NATIVE_SIGNALS
        )
        arrayAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = arrayAdapter

        oomScenarioSpinner = rootView.findViewById(R.id.oom_scenario_spinner)
        val oomAdapter = ArrayAdapter(
            currentContext,
            android.R.layout.simple_spinner_item,
            OomScenario.values()
        )
        oomAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        oomScenarioSpinner.adapter = oomAdapter

        return rootView
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewModel = ViewModelProvider(this)[CrashViewModel::class.java]
    }

    // endregion

    // region View.OnClickListener

    override fun onClick(v: View) {
        when (v.id) {
            R.id.action_java_crash -> triggerCrash()
            R.id.action_ndk_crash -> triggerNdkCrash()
            R.id.action_anr_cpu -> triggerANRByCpuActivity()
            R.id.action_anr_lock -> triggerANRByLockContention()
            R.id.action_anr_native_only -> triggerNativeOnlyANR()
            R.id.action_oom -> triggerOOM()
        }
    }

    //endregion

    // region Internal

    private fun triggerCrash(): Int {
        val className = javaClass.simpleName
        val i = className.length - className.uppercase(Locale.US).length
        return className.length / i
    }

    private fun triggerNdkCrash() {
        val signal = (spinner.selectedItem as? NativeSignal)?.signal ?: SIGILL
        simulateNdkCrash(signal)
    }

    private fun triggerANRByCpuActivity() {
        // Simulate an ANR by running a CPU-intensive busy loop on the main thread.
        // Unlike Thread.sleep, this keeps the main thread schedulable but fully blocked
        // processing work, which better exercises the system ANR detection path.
        mainThreadHandler.postDelayed({
            var dummy = 0.0
            val end = System.currentTimeMillis() + 100_000L
            while (System.currentTimeMillis() < end) {
                // Tight math loop to saturate the CPU on the main thread.
                dummy += sqrt(Math.random() * Double.MAX_VALUE)
                if (dummy.isInfinite()) dummy = 0.0
            }
        }, 1)
    }

    private fun triggerANRByLockContention() {
        val lock = Any()
        val latch = CountDownLatch(1)
        Thread({
            synchronized(lock) {
                latch.countDown()
                // hold it for 20s - 15s is ANR threshold on emulator
                Thread.sleep(20_000L)
            }
        }, "lock-keeper").start()
        latch.await()
        synchronized(lock) {
            // do nothing
        }
    }

    private fun triggerNativeOnlyANR() {
        Timber.i("Triggering native-only ANR on the main thread")
        if (!simulateNativeOnlyAnr()) {
            Timber.e("Failed to configure native-only ANR SIGQUIT absorption")
        }
    }

    private fun triggerOOM() {
        val scenario = oomScenarioSpinner.selectedItem as? OomScenario ?: OomScenario.BYTE_ARRAY_LEAK
        if (!oomScenarioRunning.compareAndSet(false, true)) {
            Timber.i("OOM: Scenario already running, ignoring tap for $scenario")
            return
        }
        Thread({
            Timber.i("OOM: Starting scenario $scenario")
            when (scenario) {
                OomScenario.BYTE_ARRAY_LEAK -> leakByteArrays()
                OomScenario.SMALL_OBJECTS_LEAK -> leakSmallObjects()
                OomScenario.MAP_CACHE_LEAK -> leakMapCache()
                OomScenario.BITMAP_ACCUMULATION -> accumulateBitmaps()
                OomScenario.ONE_OVERSIZED_ALLOCATION -> allocateOversized()
            }
        }, "oom-$scenario").start()
    }

    private fun leakByteArrays() {
        while (true) {
            byteArrayLeakHolder.add(ByteArray(10 * MB))
            Timber.i("OOM: Retained ${byteArrayLeakHolder.size} x 10 MB byte arrays")
        }
    }

    private fun leakSmallObjects() {
        var count = 0L
        while (true) {
            smallObjectsLeakHolder.add(LeakedSmallObject(count, "item-$count"))
            count++
            if (count % 1_000_000L == 0L) {
                Timber.i("OOM: Retained $count small objects")
            }
        }
    }

    private fun leakMapCache() {
        var key = 0
        while (true) {
            mapCacheLeakHolder[String.format(Locale.US, "cache-key-%d", key++)] = ByteArray(256 * KB)
            if (key % 100 == 0) {
                Timber.i("OOM: Cache holds ${mapCacheLeakHolder.size} x 256 KB entries")
            }
        }
    }

    /**
     * Since API 26 bitmap pixels live in native memory, so bitmaps alone usually end in a
     * low-memory-killer kill rather than a Java OOM. Each 1024x1024 bitmap holds 4 MB of
     * native memory and is paired with an 8 MB Java-heap chunk, so the Java heap fills twice
     * as fast as native memory and the process ends with an OutOfMemoryError; the dump then
     * shows both the bitmap holder and its pressure holder.
     */
    private fun accumulateBitmaps() {
        while (true) {
            bitmapAccumulationHolder.add(createBitmap(1024, 1024))
            bitmapJavaHeapPressureHolder.add(ByteArray(8 * MB))
            Timber.i("OOM: Retained ${bitmapAccumulationHolder.size} x 1024x1024 bitmaps")
        }
    }

    /**
     * A single ~3.3 GB allocation fails immediately, so nothing is retained:
     * the heap dump shows the app at rest, without a visible culprit.
     */
    private fun allocateOversized() {
        createBitmap(38400, 21600)
    }

    // endregion

    // region Native

    private external fun simulateNdkCrash(signal: Int)

    private external fun simulateNativeOnlyAnr(): Boolean

    // endregion

    private data class NativeSignal(val signal: Int, val label: String) {
        override fun toString(): String {
            return label
        }
    }

    private class LeakedSmallObject(val id: Long, val label: String)

    private enum class OomScenario(private val label: String) {
        BYTE_ARRAY_LEAK("Byte array leak"),
        SMALL_OBJECTS_LEAK("Small objects leak"),
        MAP_CACHE_LEAK("Map cache leak"),
        BITMAP_ACCUMULATION("Bitmap accumulation"),
        ONE_OVERSIZED_ALLOCATION("Oversized allocation (app at rest)");

        override fun toString(): String = label
    }

    companion object {

        private const val KB = 1024
        private const val MB = 1024 * KB

        const val SIGILL = 4 // "Illegal instruction
        const val SIGABRT = 6 // "Abort program"
        const val SIGSEGV = 11 // "Segmentation violation (invalid memory reference)"

        private val NATIVE_SIGNALS = listOf(
            NativeSignal(SIGSEGV, "Invalid Memory"),
            NativeSignal(SIGABRT, "Abort Program"),
            NativeSignal(SIGILL, "Illegal Instruction")
        )
    }
}
