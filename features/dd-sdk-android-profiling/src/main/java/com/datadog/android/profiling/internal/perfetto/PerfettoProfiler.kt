/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.profiling.internal.perfetto

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ProfilingResult
import androidx.annotation.RequiresApi
import androidx.core.os.ProfilingRequest
import androidx.core.os.SystemTraceRequestBuilder
import androidx.core.os.requestProfiling
import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.utils.scheduleSafe
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.profiling.internal.Profiler
import com.datadog.android.profiling.internal.ProfilerCallback
import com.datadog.android.profiling.internal.ProfilingStartReason
import com.datadog.android.profiling.internal.ProfilingStatusListener
import com.datadog.android.profiling.internal.telemetry.ProfilingTelemetry
import com.datadog.android.profiling.internal.telemetry.ProfilingTelemetryEvent
import com.datadog.android.profiling.internal.time.MutableTimeProvider
import com.datadog.android.profiling.internal.trigger.ProfilingManagerTriggerRegistrar
import com.datadog.android.profiling.internal.trigger.ProfilingTriggerListener
import com.datadog.android.profiling.internal.trigger.ProfilingTriggerRegistrar
import com.datadog.android.profiling.internal.utils.canProfilingModuleRecordNoStackSamples
import com.datadog.android.profiling.internal.utils.fileDeleteSafe
import com.datadog.android.profiling.internal.utils.fileSizeSafe
import com.datadog.android.profiling.internal.utils.getProfilingModuleLongVersionCode
import java.io.File
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import kotlin.random.Random

/**
 * Profiler based on Android's [requestProfiling] API to record callstack samples.
 *
 * Supports multiple start reasons including application launch, RUM operations, and continuous profiling.
 *
 * @param timeProvider The time provider to use to get the current time.
 * @param scheduledExecutorService the executor service to run the profiling task on.
 * @param profilingTelemetry shared telemetry helper that buffers metric events until a logger is
 * available and dispatches them through the unified `[Mobile Metric] Profiling Session` envelope.
 * @param triggerRegistrar registrar that owns the system ANR profiling-trigger lifecycle.
 * The profiler passes its internal listener to it at register time; the listener
 * captures the profiler's `callback` so the registered SDK instance receives the detection.
 * @param buildSdkVersionProvider Build.VERSION.SDK_INT provider used for the test.
 * @param stackSampleDetector detector of application launch and continuous traces without stack samples, which
 * are discarded when recorded by an affected version of the profiling system package.
 */
@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
internal class PerfettoProfiler(
    override val timeProvider: MutableTimeProvider,
    override val scheduledExecutorService: ScheduledExecutorService,
    internal val profilingTelemetry: ProfilingTelemetry = ProfilingTelemetry(),
    internal val triggerRegistrar: ProfilingTriggerRegistrar =
        ProfilingManagerTriggerRegistrar(timeProvider, scheduledExecutorService, profilingTelemetry),
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT,
    private val stackSampleDetector: StackSampleDetector = PerfettoStackSampleDetector()
) : Profiler {

    internal var stopSignal: CancellationSignal? = null
    private val resultCallback: Consumer<ProfilingResult>

    // Whether a profiling session is currently running.
    private val isRunning: AtomicBoolean = AtomicBoolean(false)

    @Volatile
    private var isPackageVersionResolved = false

    private val packageVersionLock = Any()

    @Volatile
    private var profilingStartTime = 0L

    // Monotonic (boot-relative) captures used for duration and callback-delay, which must
    // keep advancing during deep sleep and be immune to wall-clock adjustments.
    @Volatile
    private var profilingStartElapsedMs = 0L

    @Volatile
    private var profilingStopElapsedMs = 0L

    @Volatile
    private var profilingStartReason: ProfilingStartReason = ProfilingStartReason.UNKNOWN

    @Volatile
    private var profilingAppStartInfo: String? = null

    @Volatile
    private var profilingSamplingRateHz: Int = PROFILING_SAMPLING_RATE_APP_LAUNCH

    @Volatile
    override var internalLogger: InternalLogger? = null
        set(value) {
            field = value
            triggerRegistrar.internalLogger = value
            profilingTelemetry.internalLogger = value
        }

    @Volatile
    private var anrTriggerEnabled: Boolean = true

    internal val triggerListener = ProfilingTriggerListener { event, result ->
        callback?.onAnrDetected(event, result)
    }

    @Volatile
    private var extendLaunchSession = false

    @Volatile
    private var callback: ProfilerCallback? = null

    private val statusLock = Any()
    private var statusListener: ProfilingStatusListener = NoOpProfilingStatusListener

    init {
        resultCallback = Consumer<ProfilingResult> { result ->
            val resultCallbackTime = timeProvider.getDeviceTimestampMillis()
            val resultCallbackElapsedMs = timeProvider.getDeviceElapsedRealtimeMillis()
            // profilingStopElapsedMs is 0L when profiling ended by timeout (stop() was never
            // called). In that case, fall back to the callback elapsed time so duration is
            // still meaningful.
            val effectiveStopElapsedMs =
                if (profilingStopElapsedMs > 0L) profilingStopElapsedMs else resultCallbackElapsedMs
            val duration = effectiveStopElapsedMs - profilingStartElapsedMs
            val resultCallbackDelayMs =
                if (profilingStopElapsedMs > 0L) resultCallbackElapsedMs - profilingStopElapsedMs else 0L
            val startReason = ProfilingStartReason.entries.firstOrNull { it.value == result.tag.orEmpty() }
                ?: ProfilingStartReason.UNKNOWN
            val resultFilePath = result.resultFilePath
            // Read before the result is delivered, as a trace without stack samples is deleted.
            val fileSize = fileSizeSafe(resultFilePath, internalLogger)
            val hasNoStackSamples = if (result.errorCode == ProfilingResult.ERROR_NONE && resultFilePath != null) {
                // TODO RUM-13679: need to delete the file after it is no longer needed
                deliverResult(resultFilePath, startReason, resultCallbackTime)
            } else {
                notifyCallbacks { onFailure(startReason) }
                null
            }
            updateRunningStatus(false)
            profilingTelemetry.report(
                ProfilingTelemetryEvent.SessionEnd(
                    startReason = profilingStartReason.value,
                    appStartInfo = profilingAppStartInfo,
                    errorCode = result.errorCode,
                    errorMessage = result.errorMessage,
                    fileSize = fileSize,
                    durationMs = duration,
                    resultCallbackDelayMs = resultCallbackDelayMs,
                    stopReason = resolveStopReason(result.errorCode),
                    bufferSizeKb = BUFFER_SIZE_KB,
                    samplingFrequencyHz = profilingSamplingRateHz,
                    hasNoStackSamples = hasNoStackSamples
                )
            )
        }
    }

    private fun buildStackSamplingRequest(
        startReason: ProfilingStartReason,
        durationMs: Int
    ): ProfilingRequest {
        val samplingRateHz = getSamplingRateHz(startReason)
        profilingSamplingRateHz = samplingRateHz
        return CancellationSignal().let {
            this.stopSignal = it

            val requestBuilder = SystemTraceRequestBuilder()
                .setCancellationSignal(it)
                .setTag(startReason.value)
                .setBufferSizeKb(BUFFER_SIZE_KB)
                .setDurationMs(durationMs)

            // SystemTraceRequestBuilder does not expose its underlying params Bundle, so we reach
            // the private `mParams` field via reflection to enable stack sampling on the trace.
            requestBuilder.systemTraceParams()?.apply {
                putBoolean(KEY_COLLECT_STACK_SAMPLING, true)
                putInt(KEY_FREQUENCY_HZ, samplingRateHz)
            }

            requestBuilder.build()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun SystemTraceRequestBuilder.systemTraceParams(): Bundle? {
        return try {
            val field = SystemTraceRequestBuilder::class.java.getDeclaredField(FIELD_NAME_PARAMS)
            field.isAccessible = true
            field.get(this) as? Bundle
        } catch (e: Exception) {
            internalLogger?.log(
                level = InternalLogger.Level.ERROR,
                target = InternalLogger.Target.MAINTAINER,
                messageBuilder = { "Failed to access SystemTraceRequestBuilder params via reflection" },
                throwable = e
            )
            null
        }
    }

    private fun getSamplingRateHz(startReason: ProfilingStartReason): Int {
        return if (startReason == ProfilingStartReason.APPLICATION_LAUNCH) {
            PROFILING_SAMPLING_RATE_APP_LAUNCH
        } else {
            PROFILING_SAMPLING_RATE_CONTINUOUS
        }
    }

    private fun notifyCallbacks(dispatch: ProfilerCallback.() -> Unit) {
        if (isRunning.get()) {
            callback?.dispatch()
        }
    }

    override fun start(
        appContext: Context,
        startReason: ProfilingStartReason,
        additionalAttributes: Map<String, String>,
        durationMs: Int
    ) {
        val effectiveDurationMs =
            if (durationMs > 0) durationMs else getDefaultDurationMs(startReason)
        // profiling will be launched when no session is currently running.
        if (updateRunningStatus(true)) {
            profilingStartTime = timeProvider.getDeviceTimestampMillis()
            profilingStartElapsedMs = timeProvider.getDeviceElapsedRealtimeMillis()
            profilingStopElapsedMs = 0L
            profilingStartReason = startReason
            profilingAppStartInfo = additionalAttributes[ProfilingTelemetry.KEY_APP_START_INFO]
            requestProfiling(
                appContext,
                buildStackSamplingRequest(startReason, effectiveDurationMs),
                scheduledExecutorService,
                resultCallback
            )
            if (startReason == ProfilingStartReason.APPLICATION_LAUNCH) {
                scheduledExecutorService.scheduleSafe(
                    operationName = OPERATION_NAME_APP_LAUNCH_PROFILING_SCHEDULE,
                    delay = APP_LAUNCH_PROFILING_MAX_DURATION_MS,
                    unit = TimeUnit.MILLISECONDS,
                    internalLogger = internalLogger ?: InternalLogger.UNBOUND,
                    runnable = {
                        stopSignal?.let { signal ->
                            if (profilingStartReason == ProfilingStartReason.APPLICATION_LAUNCH &&
                                !signal.isCanceled && !extendLaunchSession
                            ) {
                                signal.cancel()
                            }
                        }
                    }
                )
            }
        }
    }

    override fun stop() {
        if (isRunning.get()) {
            // note: if we call this while another request is being built, stopSignal will be
            // overwritten by that time. Probably need to allow a single profiler instance and stop profiler before
            // starting another request.
            stopSignal?.cancel()
            profilingStopElapsedMs = timeProvider.getDeviceElapsedRealtimeMillis()
        }
    }

    override fun isRunning(): Boolean {
        return isRunning.get()
    }

    override fun registerProfilingCallback(
        appContext: Context,
        callback: ProfilerCallback
    ) {
        synchronized(this) {
            this.callback = callback
            if (buildSdkVersionProvider.isAtLeastBaklava && anrTriggerEnabled) {
                triggerRegistrar.register(appContext, triggerListener)
            }
        }
    }

    override fun unregisterProfilingCallback(appContext: Context) {
        synchronized(this) {
            callback = null
            if (buildSdkVersionProvider.isAtLeastBaklava && anrTriggerEnabled) {
                triggerRegistrar.unregister(appContext)
            }
        }
    }

    override fun registerProfilerStatusListener(listener: ProfilingStatusListener) {
        synchronized(statusLock) {
            if (statusListener === NoOpProfilingStatusListener) {
                statusListener = listener
                listener.onProfilingStatusChange(isRunning.get())
            }
        }
    }

    override fun unregisterProfilerStatusListener(listener: ProfilingStatusListener) {
        synchronized(statusLock) {
            if (statusListener === listener) {
                statusListener = NoOpProfilingStatusListener
            }
        }
    }

    private fun updateRunningStatus(newStatus: Boolean): Boolean {
        // Deliver the initial snapshot and later transitions in the same order, even
        // when registration and completion happen on different threads.
        return synchronized(statusLock) {
            val changed = isRunning.compareAndSet(!newStatus, newStatus)
            if (changed) {
                statusListener.onProfilingStatusChange(newStatus)
            }
            changed
        }
    }

    override fun setExtendLaunchSession(extend: Boolean) {
        this.extendLaunchSession = extend
    }

    override fun setAnrTriggerEnabled(enabled: Boolean) {
        this.anrTriggerEnabled = enabled
    }

    override fun resolveProfilingPackageVersionCode(appContext: Context) {
        profilingPackageVersionCode(appContext)
    }

    private fun profilingPackageVersionCode(appContext: Context): Long {
        if (!isPackageVersionResolved) {
            synchronized(packageVersionLock) {
                if (!isPackageVersionResolved) {
                    profilingTelemetry.profilingPackageVersionCode =
                        appContext.packageManager.getProfilingModuleLongVersionCode(
                            internalLogger ?: InternalLogger.UNBOUND
                        )
                    isPackageVersionResolved = true
                }
            }
        }
        return profilingTelemetry.profilingPackageVersionCode
    }

    /**
     * Delivers a successful profiling result to the callback, unless the trace is expected to hold stack samples
     * but has none: such a trace is deleted and reported as a failure, so that nothing relies on it.
     *
     * @return true if the trace was discarded because it has no stack sample, false if it has some, or null if it
     * was not checked.
     */
    private fun deliverResult(
        resultFilePath: String,
        startReason: ProfilingStartReason,
        resultCallbackTime: Long
    ): Boolean? {
        val areStackSamplesMissing = checkHasNoStackSamples(resultFilePath, startReason)
        if (areStackSamplesMissing == true) {
            fileDeleteSafe(resultFilePath, internalLogger)
            notifyCallbacks { onFailure(startReason) }
        } else {
            notifyCallbacks {
                onSuccess(
                    PerfettoResult(
                        start = profilingStartTime,
                        startReason = startReason,
                        end = resultCallbackTime,
                        resultFilePath = resultFilePath,
                        profileTypes = listOf(ProfileType.STACK_SAMPLING)
                    )
                )
            }
        }
        return areStackSamplesMissing
    }

    /**
     * @return true if the trace is expected to hold stack samples but has none, false if it has some, or null if it
     * was not checked.
     */
    private fun checkHasNoStackSamples(resultFilePath: String, startReason: ProfilingStartReason): Boolean? {
        // Resolved during the feature initialization: until then, the version is unknown and the trace is not checked.
        val shouldCheck = startReason in EMPTY_TRACE_CHECKED_START_REASONS &&
            canProfilingModuleRecordNoStackSamples(profilingTelemetry.profilingPackageVersionCode)
        return if (shouldCheck) {
            stackSampleDetector.hasNoStackSamples(File(resultFilePath), internalLogger ?: InternalLogger.UNBOUND)
        } else {
            null
        }
    }

    private fun resolveStopReason(errorCode: Int): String {
        return if (profilingStopElapsedMs > 0L) {
            ProfilingTelemetry.STOPPED_REASON_MANUAL
        } else {
            when (errorCode) {
                ProfilingResult.ERROR_NONE -> ProfilingTelemetry.STOPPED_REASON_TIMEOUT
                else -> ProfilingTelemetry.STOPPED_REASON_ERROR
            }
        }
    }

    private fun getDefaultDurationMs(startReason: ProfilingStartReason): Int {
        // Application launch profiling should always be considered as the first window of
        // continuous profiling by default since the duration is not mutable after requesting,
        // but the effective max duration will be controlled by an external timer if continuous
        // profiling is not enabled by users.
        return if (startReason == ProfilingStartReason.APPLICATION_LAUNCH) {
            // Randomize t1 ∈ (0, CONTINUOUS_WINDOW] to provide phase jitter across sessions,
            // avoiding systematic cooldown gaps at predictable time points.
            @Suppress("UnsafeThirdPartyFunctionCall")
            // Until is always bigger than from.
            Random.nextInt(
                APP_LAUNCH_PROFILING_MAX_DURATION_MS.toInt(),
                PROFILING_MAX_DURATION_MS_CONTINUOUS + 1
            )
        } else {
            PROFILING_MAX_DURATION_MS_CONTINUOUS
        }
    }

    private object NoOpProfilingStatusListener : ProfilingStatusListener {
        override fun onProfilingStatusChange(isRunning: Boolean) = Unit
    }

    companion object {

        // Duration is based on the current P99 TTID metric.
        internal val APP_LAUNCH_PROFILING_MAX_DURATION_MS = TimeUnit.SECONDS.toMillis(10)

        // Duration for continuous profiling cycles (1-minute active window per cycle).
        private const val PROFILING_MAX_DURATION_MS_CONTINUOUS = 60_000

        // Currently we give an estimated maximum size of profiling result to ~148MB, it can be
        // increased or configurable if needed.
        private const val BUFFER_SIZE_KB = 151200 // ~148MB

        // 201Hz for app launch: higher accuracy to capture startup behavior.
        internal const val PROFILING_SAMPLING_RATE_APP_LAUNCH = 201

        // 101Hz for continuous profiling: lower overhead for sustained background recording.
        internal const val PROFILING_SAMPLING_RATE_CONTINUOUS = 101

        // Re-exported from ProfilingTelemetry so external callers (e.g. content provider)
        // keep using the same property key when passing app-start info as an additional attribute.
        internal const val TELEMETRY_KEY_APP_START_INFO = ProfilingTelemetry.KEY_APP_START_INFO

        private const val OPERATION_NAME_APP_LAUNCH_PROFILING_SCHEDULE =
            "app_launch_profiling_schedule"

        // Private Bundle field inside SystemTraceRequestBuilder reached via reflection.
        private const val FIELD_NAME_PARAMS = "mParams"

        // Params Bundle keys used to enable callstack sampling on a system trace request.
        private const val KEY_COLLECT_STACK_SAMPLING = "KEY_COLLECT_STACK_SAMPLING"
        private const val KEY_FREQUENCY_HZ = "KEY_FREQUENCY_HZ"

        private val EMPTY_TRACE_CHECKED_START_REASONS = setOf(
            ProfilingStartReason.APPLICATION_LAUNCH,
            ProfilingStartReason.CONTINUOUS
        )
    }
}
