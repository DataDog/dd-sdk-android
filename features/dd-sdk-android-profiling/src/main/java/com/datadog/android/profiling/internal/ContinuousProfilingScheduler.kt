/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.profiling.internal

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.internal.utils.executeSafe
import com.datadog.android.core.internal.utils.scheduleSafe
import com.datadog.android.core.sampling.DeterministicSampler
import com.datadog.android.internal.sampling.DeterministicSampling
import com.datadog.android.internal.sampling.SessionSamplingIdProvider
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.profiling.ProfilingConfiguration
import com.datadog.android.profiling.internal.perfetto.ProfileType
import com.datadog.android.profiling.internal.quota.QuotaResult
import java.util.Locale
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.random.Random

@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
@Suppress("TooManyFunctions")
internal class ContinuousProfilingScheduler(
    private val appContext: Context,
    private val profiler: Profiler,
    private val sdkCore: FeatureSdkCore,
    private val timeProvider: TimeProvider,
    private val sampleRate: Float,
    private val heapAllocationEnabled: Boolean = ProfilingConfiguration.DEFAULT_HEAP_ALLOCATION_ENABLED,
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT,
    private val random: Random = Random.Default,
    private val onActiveWindowStarted: () -> Unit = {}
) {

    @Volatile
    internal var isScheduling = false

    @Volatile
    internal var currentSessionId: String? = null

    @Volatile
    internal var currentSessionSampled = false

    @Volatile
    private var launchSessionExtended = false

    // be careful with calling .cancel on this one. If executor has loggingAfterExecute call, like
    // LoggingScheduledThreadPoolExecutor does, CancellationException will be reported to telemetry.
    @Volatile
    private var pendingFuture: ScheduledFuture<*>? = null

    @Volatile
    internal var isActive: Boolean = false

    @Volatile
    internal var state: State = State.IDLE

    @Volatile
    private var cooldownWindowEndMs: Long = 0L

    @Volatile
    private var activeWindowEndMs: Long = 0L

    @Volatile
    private var remainingCooldownMs: Long = 0L

    @Volatile
    internal var lastQuotaResult: QuotaResult? = null

    private val schedulerExecutor: ScheduledExecutorService = profiler.scheduledExecutorService

    fun start(launchProfilingActive: Boolean) {
        isScheduling = sampleRate > 0f
        if (!isScheduling) {
            profiler.setExtendLaunchSession(false)
            logToUser { LOG_DISABLED }
            return
        }
        if (launchProfilingActive) {
            logToUser { LOG_WAITING_FOR_LAUNCH }
            return
        }
        // If app launch profiling is not started, then schedule a cooldown window to replace it,
        // c1 ∈ [0, 1min], otherwise wait for `onAppLaunchProfilingComplete` to be called.
        @Suppress("UnsafeThirdPartyFunctionCall") // range is always valid (0 .. max+1)
        val initialCooldownMs = Random.nextLong(0L, CONTINUOUS_COOLDOWN_DURATION_MS + 1L)
        schedulerExecutor.executeSafe(OPERATION_START, sdkCore.internalLogger) {
            if (!isScheduling) return@executeSafe
            logToUser { LOG_INITIAL_COOLDOWN.format(Locale.US, initialCooldownMs) }
            scheduleCooldown(initialCooldownMs)
        }
    }

    fun stop() {
        // Timers that fire before the cleanup below runs see isScheduling = false and skip their work.
        isScheduling = false
        isActive = false
        logToUser { LOG_STOPPED }
        schedulerExecutor.executeSafe(OPERATION_STOP, sdkCore.internalLogger) {
            pendingFuture?.cancel(false)
            pendingFuture = null
            state = State.IDLE
            isActive = false
        }
    }

    fun onActiveWindowEnded() {
        isActive = false
    }

    fun onAppLaunchProfilingComplete() {
        schedulerExecutor.executeSafe(OPERATION_LAUNCH_COMPLETE, sdkCore.internalLogger) {
            // Launch profiling can finish during ProfilingFeature.onInitialize() after start(false)
            // has already begun a cycle; don't restart it.
            val isWaitingToStart = state == State.IDLE || state == State.PAUSED_IDLE
            if (!isScheduling || !isWaitingToStart) return@executeSafe
            logToUser { LOG_LAUNCH_COMPLETE }
            scheduleCooldown(jitter(CONTINUOUS_COOLDOWN_DURATION_MS))
        }
    }

    fun onRumSessionRenewed(sessionId: String, rumSessionSampleRate: Float) {
        val sampler = createSessionSampler(rumSessionSampleRate)
        currentSessionId = sessionId
        currentSessionSampled = sampler.sample(sessionId)
        // Upgrade the launch session to extended only once, on the first sampled-in renewal.
        // If the renewal arrives after the 10s safety-net has fired, the launch profile has
        // already been cancelled and this call is a no-op.
        if (currentSessionSampled && !launchSessionExtended) {
            profiler.setExtendLaunchSession(true)
            launchSessionExtended = true
        }
        logToUser {
            LOG_RUM_SESSION_DECISION.format(
                Locale.US,
                rumSessionSampleRate,
                currentSessionSampled
            )
        }
    }

    private fun createSessionSampler(rumSessionSampleRate: Float): DeterministicSampler<String> {
        val effectiveRate = DeterministicSampling.combinedSampleRate(
            rumSessionSampleRate = rumSessionSampleRate,
            featureSampleRate = sampleRate
        )
        return DeterministicSampler(SessionSamplingIdProvider::provideId, effectiveRate)
    }

    /**
     * Called by [ProfilingLifecycleCallback] when the app moves to the background.
     *
     * During an active profiling window, a 10-second grace period is started so brief
     * interruptions (notification shade, quick-settings) do not truncate the session.
     * During a cooldown, the timer is paused and resumed on foreground with the remaining time.
     */
    fun onBackground() {
        schedulerExecutor.executeSafe(OPERATION_ON_BACKGROUND, sdkCore.internalLogger) {
            if (!isScheduling) return@executeSafe
            when (state) {
                State.IDLE -> state = State.PAUSED_IDLE

                State.ACTIVE -> {
                    scheduleTimer(OPERATION_GRACE_PERIOD, BACKGROUND_GRACE_PERIOD_MS) {
                        onGracePeriodExpired()
                    }
                    state = State.GRACE_PERIOD
                    val remaining = max(0L, activeWindowEndMs - timeProvider.getDeviceTimestampMillis())
                    logToUser { LOG_BACKGROUND_GRACE_PERIOD.format(Locale.US, remaining) }
                }

                State.COOLDOWN -> {
                    remainingCooldownMs =
                        max(0L, cooldownWindowEndMs - timeProvider.getDeviceTimestampMillis())
                    pendingFuture?.cancel(false)
                    state = State.PAUSED_COOLDOWN
                    logToUser {
                        LOG_BACKGROUND_COOLDOWN_PAUSED.format(
                            Locale.US,
                            remainingCooldownMs
                        )
                    }
                }

                State.GRACE_PERIOD, State.PAUSED_COOLDOWN, State.PAUSED_AFTER_GRACE, State.PAUSED_IDLE -> Unit
            }
        }
    }

    /**
     * Called by [ProfilingLifecycleCallback] when the app returns to the foreground.
     *
     * - [State.GRACE_PERIOD]: cancel the grace timer; resume the active window for its remaining time.
     * - [State.PAUSED_COOLDOWN]: resume the cooldown with the remaining time.
     * - [State.PAUSED_AFTER_GRACE]: start a fresh jittered cooldown.
     * - [State.PAUSED_IDLE]: go back to [State.IDLE] and keep waiting for the first cycle.
     */
    fun onForeground() {
        schedulerExecutor.executeSafe(OPERATION_ON_FOREGROUND, sdkCore.internalLogger) {
            if (!isScheduling) return@executeSafe
            when (state) {
                State.PAUSED_IDLE -> state = State.IDLE

                State.GRACE_PERIOD -> {
                    val remaining = max(0L, activeWindowEndMs - timeProvider.getDeviceTimestampMillis())
                    scheduleActiveWindowEnd(remaining)
                    state = State.ACTIVE
                    logToUser { LOG_FOREGROUND_RESUMED_ACTIVE }
                }

                State.PAUSED_COOLDOWN -> {
                    scheduleCooldown(remainingCooldownMs)
                    logToUser {
                        LOG_FOREGROUND_RESUMED_COOLDOWN.format(
                            Locale.US,
                            remainingCooldownMs
                        )
                    }
                }

                State.PAUSED_AFTER_GRACE -> {
                    scheduleCooldown(jitter(CONTINUOUS_COOLDOWN_DURATION_MS))
                    logToUser { LOG_FOREGROUND_AFTER_GRACE }
                }

                State.IDLE, State.ACTIVE, State.COOLDOWN -> Unit
            }
        }
    }

    private fun onGracePeriodExpired() {
        state = State.PAUSED_AFTER_GRACE
        isActive = false
        profiler.stop()
        logToUser { LOG_GRACE_PERIOD_EXPIRED }
    }

    private fun scheduleNextCycle() {
        val activeMs = jitter(CONTINUOUS_WINDOW_DURATION_MS)
        if (currentSessionSampled) {
            val quota = lastQuotaResult
            if (quota == null || quota.decision == QuotaResult.Decision.DENIED) {
                logToUser {
                    if (quota == null) {
                        LOG_QUOTA_PENDING
                    } else {
                        LOG_QUOTA_DENIED.format(Locale.US, quota.reason.rawValue)
                    }
                }
                scheduleCooldown(activeMs)
                return
            }
            val profileType = selectProfileType()
            onActiveWindowStarted()
            isActive = true
            state = State.ACTIVE
            logToUser { LOG_ACTIVE_WINDOW_STARTED.format(Locale.US, activeMs, profileType.value) }
            profiler.start(
                appContext = appContext,
                startReason = ProfilingStartReason.CONTINUOUS,
                additionalAttributes = emptyMap(),
                durationMs = activeMs.toInt(),
                profileType = profileType
            )
        } else {
            logToUser { LOG_ACTIVE_WINDOW_SKIPPED }
            // Skipped windows behave like cooldown for lifecycle purposes.
            state = State.COOLDOWN
            cooldownWindowEndMs = timeProvider.getDeviceTimestampMillis() + activeMs
        }

        scheduleActiveWindowEnd(activeMs)
    }

    private fun selectProfileType(): ProfileType {
        // Restrict continuous heap allocation profiling to API 37.2+ until the API 35-37.1
        // heuristic memory monitor is available to supply memory warning gating signals.
        return if (
            heapAllocationEnabled &&
            buildSdkVersionProvider.isAtLeastCinnamonBun2 &&
            random.nextBoolean()
        ) {
            ProfileType.HEAP_PROFILE
        } else {
            ProfileType.STACK_SAMPLING
        }
    }

    private fun scheduleActiveWindowEnd(delayMs: Long) {
        activeWindowEndMs = timeProvider.getDeviceTimestampMillis() + delayMs
        scheduleTimer(OPERATION_ACTIVE_WINDOW_END, delayMs) {
            val cooldownMs = jitter(CONTINUOUS_COOLDOWN_DURATION_MS)
            logToUser { LOG_ACTIVE_WINDOW_ENDED.format(Locale.US, cooldownMs) }
            scheduleCooldown(cooldownMs)
        }
    }

    private fun scheduleCooldown(cooldownMs: Long) {
        if (state == State.PAUSED_IDLE) {
            // The first cycle is starting while the app is in background; resume it on foreground.
            remainingCooldownMs = cooldownMs
            state = State.PAUSED_COOLDOWN
            logToUser { LOG_COOLDOWN_DEFERRED_IN_BACKGROUND.format(Locale.US, cooldownMs) }
            return
        }
        state = State.COOLDOWN
        cooldownWindowEndMs = timeProvider.getDeviceTimestampMillis() + cooldownMs
        scheduleTimer(OPERATION_COOLDOWN_END, cooldownMs) { scheduleNextCycle() }
    }

    /**
     * Replaces the pending timer, so that only one timer is ever scheduled. Must be called on
     * [schedulerExecutor]. The task is skipped if [stop] was called before it fires.
     *
     * The task clears [pendingFuture] when it starts, so that a task scheduling the next timer
     * doesn't cancel its own running future.
     */
    private fun scheduleTimer(operationName: String, delayMs: Long, task: () -> Unit) {
        pendingFuture?.cancel(false)
        pendingFuture = schedulerExecutor.scheduleSafe(
            operationName = operationName,
            delay = delayMs,
            unit = TimeUnit.MILLISECONDS,
            internalLogger = sdkCore.internalLogger
        ) {
            pendingFuture = null
            if (isScheduling) task()
        }
    }

    private fun jitter(base: Long): Long {
        val delta = (base * JITTER_FACTOR).toLong()
        @Suppress("UnsafeThirdPartyFunctionCall") // delta is always < base, so range is valid
        return base + Random.nextLong(-delta, delta + 1L)
    }

    private fun logToUser(message: () -> String) {
        sdkCore.internalLogger.log(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.USER,
            message
        )
    }

    internal enum class State {
        /**
         * Continuous profiler has not started, or it's sampled out. No timer is running.
         * Backgrounding here transitions to [PAUSED_IDLE].
         */
        IDLE,

        /**
         * Between active windows. The cooldown timer is running in the foreground and will fire
         * [scheduleNextCycle] when it expires. Backgrounding here transitions to [PAUSED_COOLDOWN].
         */
        COOLDOWN,

        /**
         * Profiler is currently running its active window. Backgrounding here transitions to
         * [GRACE_PERIOD]. The active-window-end timer fires when the window completes and
         * schedules the next cooldown.
         */
        ACTIVE,

        /**
         * Was [ACTIVE]; app moved to background. The grace timer is running. Foregrounding
         * within the grace period returns to [ACTIVE] for the active window's remaining time.
         * If the grace timer expires first, transitions to [PAUSED_AFTER_GRACE] and the
         * profiler is stopped.
         */
        GRACE_PERIOD,

        /**
         * Was [COOLDOWN]; app is in background. The cooldown timer was cancelled and the
         * remaining time is saved in [remainingCooldownMs]. Foregrounding resumes [COOLDOWN]
         * with that remainder.
         */
        PAUSED_COOLDOWN,

        /**
         * Grace period expired while still in background. The profiler has been stopped and
         * no timer is running. Foregrounding starts a fresh jittered [COOLDOWN].
         */
        PAUSED_AFTER_GRACE,

        /**
         * Was [IDLE]; app is in background. A cycle that starts now goes to [PAUSED_COOLDOWN] instead
         * of scheduling a timer. Foregrounding returns to [IDLE].
         */
        PAUSED_IDLE
    }

    companion object {

        // Base active window duration: 1 minute (±20% jitter applied per cycle).
        internal const val CONTINUOUS_WINDOW_DURATION_MS = 60_000L

        // Base cooldown duration: 1 minute (±20% jitter applied per cycle).
        internal const val CONTINUOUS_COOLDOWN_DURATION_MS = 60_000L

        // Grace period before stopping an active session when app moves to background.
        internal const val BACKGROUND_GRACE_PERIOD_MS = 10_000L

        // Fraction of base duration used as jitter range (±20%).
        private const val JITTER_FACTOR = 0.20

        private const val OPERATION_ACTIVE_WINDOW_END = "continuous_profiling_active_window"
        private const val OPERATION_COOLDOWN_END = "continuous_profiling_cooldown"
        private const val OPERATION_GRACE_PERIOD = "continuous_profiling_grace_period"
        private const val OPERATION_ON_BACKGROUND = "continuous_profiling_on_background"
        private const val OPERATION_ON_FOREGROUND = "continuous_profiling_on_foreground"
        private const val OPERATION_START = "continuous_profiling_start"
        private const val OPERATION_STOP = "continuous_profiling_stop"
        private const val OPERATION_LAUNCH_COMPLETE = "continuous_profiling_launch_complete"

        internal const val LOG_DISABLED =
            "Continuous profiling disabled (continuousSampleRate=0)."
        internal const val LOG_WAITING_FOR_LAUNCH =
            "Continuous profiling enabled; waiting for app launch profiling to complete."
        internal const val LOG_INITIAL_COOLDOWN =
            "Continuous profiling enabled; initial cooldown %sms before first active window."
        internal const val LOG_STOPPED =
            "Continuous profiling stopped."
        internal const val LOG_LAUNCH_COMPLETE =
            "App launch profiling complete; starting first continuous cycle."
        internal const val LOG_ACTIVE_WINDOW_STARTED =
            "Continuous profiling active window started (%sms, type=%s)."
        internal const val LOG_ACTIVE_WINDOW_SKIPPED =
            "Continuous profiling active window skipped (RUM session not sampled); cooldown still scheduled."
        internal const val LOG_ACTIVE_WINDOW_ENDED =
            "Continuous profiling active window ended; cooling down for %sms."
        internal const val LOG_BACKGROUND_GRACE_PERIOD =
            "App backgrounded during active window; grace period started (%sms remaining in active window)."
        internal const val LOG_BACKGROUND_COOLDOWN_PAUSED =
            "App backgrounded during cooldown; cooldown paused (%sms remaining)."
        internal const val LOG_COOLDOWN_DEFERRED_IN_BACKGROUND =
            "App in background; continuous profiling cooldown deferred until foreground (%sms)."
        internal const val LOG_FOREGROUND_RESUMED_ACTIVE =
            "App foregrounded; active window resumed."
        internal const val LOG_FOREGROUND_RESUMED_COOLDOWN =
            "App foregrounded; cooldown resumed (%sms remaining)."
        internal const val LOG_FOREGROUND_AFTER_GRACE =
            "App foregrounded after grace period expired; starting cooldown."
        internal const val LOG_GRACE_PERIOD_EXPIRED =
            "Grace period expired; profiler stopped."
        internal const val LOG_RUM_SESSION_DECISION =
            "RUM session decision: rumSessionSampleRate=%s, currentSessionSampled=%s."
        internal const val LOG_QUOTA_DENIED =
            "Continuous profiling skipped: quota denied (reason=%s)."
        internal const val LOG_QUOTA_PENDING =
            "Continuous profiling skipped: awaiting quota decision."
    }
}
