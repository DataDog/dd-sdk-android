/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.profiling.internal

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureContextUpdateReceiver
import com.datadog.android.api.feature.FeatureEventReceiver
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.net.RequestFactory
import com.datadog.android.api.storage.FeatureStorageConfiguration
import com.datadog.android.core.internal.utils.executeSafe
import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.lifecycle.ProcessLifecycleMonitor
import com.datadog.android.internal.profiling.ProfilerEvent
import com.datadog.android.internal.profiling.ProfilingAnrDetectedEvent
import com.datadog.android.internal.profiling.ProfilingContext
import com.datadog.android.internal.profiling.ProfilingRumContext
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumSessionConstants
import com.datadog.android.internal.rum.RumSessionState
import com.datadog.android.internal.rum.rumContext
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.internal.time.DefaultTimeProvider
import com.datadog.android.profiling.ProfilingConfiguration
import com.datadog.android.profiling.internal.perfetto.PerfettoResult
import com.datadog.android.profiling.internal.perfetto.ProfileType
import com.datadog.android.profiling.internal.quota.NoOpQuotaChecker
import com.datadog.android.profiling.internal.quota.ProfilingQuotaChecker
import com.datadog.android.profiling.internal.quota.QuotaChecker
import com.datadog.android.profiling.internal.quota.QuotaResult
import com.datadog.android.profiling.internal.trigger.NoOpPendingTriggerProfiles
import com.datadog.android.profiling.internal.trigger.PendingTriggerProfileStorage
import com.datadog.android.profiling.internal.trigger.PendingTriggerProfiles
import com.datadog.android.profiling.internal.utils.fileDeleteSafe
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
@Suppress("TooManyFunctions")
internal class ProfilingFeature(
    private val sdkCore: FeatureSdkCore,
    private val configuration: ProfilingConfiguration,
    private val profiler: Profiler,
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT
) : StorageBackedFeature,
    FeatureEventReceiver,
    FeatureContextUpdateReceiver,
    ProfilerCallback,
    ProfilingStatusListener {

    @Volatile
    internal var lastSeenRumSessionId: String? = null

    // RUM session the app launch profile belongs to: the first session seen while it is recorded.
    // Null until that session is seen. Its state and quota decision are kept apart from later
    // sessions so the launch profile is judged by its own session only. Guarded by quotaSessionLock.
    private var launchSessionId: String? = null
    private var isLaunchSessionTracked: Boolean = false
    private var launchSessionQuotaResult: QuotaResult? = null

    internal var dataWriter: ProfilingWriter = NoOpProfilingWriter()

    internal val pendingRumEvents = PendingRumEventsBuffer()

    @Volatile
    internal var pendingTriggerProfiles: PendingTriggerProfiles = NoOpPendingTriggerProfiles()

    @Volatile
    private var isLaunchProfilingActive: Boolean = false

    @Volatile
    private var perfettoResult: PerfettoResult? = null

    private val isTtidVitalReceived: AtomicBoolean = AtomicBoolean(false)
    private val isTtidProfileSent: AtomicBoolean = AtomicBoolean(false)

    @Volatile
    internal var quotaChecker: QuotaChecker = NoOpQuotaChecker()

    @Volatile
    private var quotaExecutor: ExecutorService? = null

    private lateinit var appContext: Context

    @Volatile
    internal var continuousProfilingScheduler: ContinuousProfilingScheduler? = null

    private var processLifecycleMonitor: ProcessLifecycleMonitor? = null

    @Volatile
    private var lastQuotaResult: QuotaResult? = null

    // Trigger profiles matched before a quota decision exists for their session.
    private val triggerProfilesAwaitingQuota = mutableListOf<TriggerProfile>()

    // Guards [lastSeenRumSessionId] updates against the quota check and trigger profile queueing
    // that depend on it being the current session.
    private val quotaSessionLock = Any()

    @Volatile
    private var contextState = ProfilingContext(
        continuousSampleRate = configuration.continuousSampleRate,
        applicationLaunchSampleRate = configuration.applicationLaunchSampleRate,
        isAnrEnabled = configuration.anrTriggerEnabled
    )

    override val requestFactory: RequestFactory = ProfilingRequestFactory(
        customEndpointUrl = configuration.customEndpointUrl,
        internalLogger = sdkCore.internalLogger
    )

    override val storageConfiguration: FeatureStorageConfiguration
        get() = FeatureStorageConfiguration.DEFAULT.copy(
            maxItemsPerBatch = 1
        )

    override val name: String
        get() = Feature.PROFILING_FEATURE_NAME

    override fun onInitialize(appContext: Context) {
        this.appContext = appContext
        dataWriter = ProfilingDataWriter(sdkCore)
        pendingTriggerProfiles = createPendingTriggerProfileStorage(
            executor = profiler.scheduledExecutorService
        )
        profiler.apply {
            this.timeProvider.delegate = sdkCore.timeProvider
            resolveProfilingPackageVersionCode(appContext)
            this.internalLogger = sdkCore.internalLogger
            setEnabledTriggers(
                configuration.anrTriggerEnabled,
                configuration.oomTriggerEnabled
            )
            registerProfilingCallback(appContext, this@ProfilingFeature)
            registerProfilerStatusListener(this@ProfilingFeature)
        }
        ProfilingStorage.setSampleRate(appContext, configuration.applicationLaunchSampleRate)
        // Set the profiling flag in SharedPreferences to profile for the next app launch
        ProfilingStorage.addProfilingFlag(appContext)
        isLaunchProfilingActive = profiler.isRunning()
        sdkCore.setEventReceiver(name, this)
        updateContextState { it }

        val quotaCallFactory = sdkCore.createOkHttpCallFactory {
            callTimeout(QUOTA_CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
        val qExecutor = sdkCore.createSingleThreadExecutorService(QUOTA_EXECUTOR_CONTEXT)
        quotaExecutor = qExecutor
        quotaChecker = ProfilingQuotaChecker(
            callFactory = quotaCallFactory,
            executor = qExecutor,
            internalLogger = sdkCore.internalLogger,
            onResult = ::propagateQuotaResult
        )

        val scheduler = ContinuousProfilingScheduler(
            appContext = appContext,
            profiler = profiler,
            sdkCore = sdkCore,
            timeProvider = DefaultTimeProvider(),
            sampleRate = configuration.continuousSampleRate,
            heapAllocationEnabled = configuration.heapAllocationEnabled,
            buildSdkVersionProvider = buildSdkVersionProvider,
            onActiveWindowStarted = pendingRumEvents::clear
        ).apply {
            start(launchProfilingActive = profiler.isRunning())
        }
        continuousProfilingScheduler = scheduler

        sdkCore.setContextUpdateReceiver(this)

        if (appContext is Application) {
            processLifecycleMonitor = ProcessLifecycleMonitor(ProfilingLifecycleCallback(scheduler)).apply {
                appContext.registerActivityLifecycleCallbacks(this)
            }
        }

        dispatchPendingOomProfileWrite()
    }

    override fun onStop() {
        processLifecycleMonitor?.let { monitor ->
            (appContext as? Application)?.unregisterActivityLifecycleCallbacks(monitor)
        }
        processLifecycleMonitor = null
        continuousProfilingScheduler?.stop()
        profiler.apply {
            stop()
            setTriggersEnabled(appContext, false)
            unregisterProfilingCallback(appContext)
            unregisterProfilerStatusListener(this@ProfilingFeature)
        }
        sdkCore.removeEventReceiver(name)
        sdkCore.removeContextUpdateReceiver(this)
        quotaChecker.reset()
        quotaChecker = NoOpQuotaChecker()
        quotaExecutor?.shutdownNow()
        quotaExecutor = null
        pendingTriggerProfiles.stop()
        pendingTriggerProfiles = NoOpPendingTriggerProfiles()
        synchronized(quotaSessionLock) {
            lastQuotaResult = null
            lastSeenRumSessionId = null
            launchSessionId = null
            isLaunchSessionTracked = false
            launchSessionQuotaResult = null
        }
        dropTriggerProfilesAwaitingQuota()
        pendingRumEvents.clear()
    }

    override fun onReceive(event: Any) {
        when (event) {
            is ProfilerEvent.TTIDNotTracked -> onTtidEvent()

            is ProfilerEvent.RumVitalEvent -> {
                if (isRecordingProfile()) {
                    pendingRumEvents.add(event)
                }

                if (event.type == ProfilerEvent.RumVitalEvent.Type.TTID) {
                    onTtidEvent()
                }
            }

            is ProfilerEvent.RumLongTaskEvent -> {
                if (isRecordingProfile()) {
                    pendingRumEvents.add(event)
                }
            }

            is ProfilerEvent.RumAnrEvent -> {
                if (isRecordingProfile()) {
                    pendingRumEvents.add(event)
                }
                pendingTriggerProfiles.setRumGatingEvent(event)
            }

            is ProfilerEvent.RumOomErrorEvent -> {
                // No trigger result can arrive to match this event while the OOM trigger is
                // inactive: persisting it would leave it stranded until it expires.
                if (profiler.isOomTriggerRegistered) {
                    pendingTriggerProfiles.setRumGatingEvent(event)
                }
            }

            is ProfilerEvent.RumMemoryWarningEvent -> {
                if (isRecordingProfile()) {
                    pendingRumEvents.add(event)
                }
            }

            else -> sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                {
                    UNSUPPORTED_EVENT_TYPE.format(
                        Locale.US,
                        event::class.java.canonicalName
                    )
                }
            )
        }
    }

    override fun onSuccess(result: PerfettoResult) {
        perfettoResult = result
        tryWriteProfilingEvent()
    }

    override fun onFailure(startReason: ProfilingStartReason) {
        if (startReason == ProfilingStartReason.APPLICATION_LAUNCH) {
            // Launch profiling ended with error such as rate limiting error.
            // Unblock the continuous scheduler so it doesn't wait forever.
            isLaunchProfilingActive = false
            pendingRumEvents.clear()
            continuousProfilingScheduler?.onAppLaunchProfilingComplete()
        } else if (startReason == ProfilingStartReason.CONTINUOUS) {
            continuousProfilingScheduler?.onActiveWindowEnded()
            pendingRumEvents.clear()
        }
    }

    override fun onAnrDetected(event: ProfilingAnrDetectedEvent, result: PerfettoResult) {
        sdkCore.getFeature(Feature.RUM_FEATURE_NAME)?.sendEvent(event)
        pendingTriggerProfiles.setProfilingResult(result)
    }

    override fun onOomTriggerRegisteredChanged(isRegistered: Boolean) {
        updateContextState { it.copy(isOomTriggerRegistered = isRegistered) }
    }

    override fun onOutOfMemoryDetected(result: PerfettoResult) {
        // RUM already generates its own OOM error event, so the profiling feature
        // does not forward a separate OOM event.
        pendingTriggerProfiles.setProfilingResult(result)
    }

    private fun onTtidEvent() {
        if (isTtidVitalReceived.getAndSet(true)) return

        if (continuousProfilingScheduler?.currentSessionSampled != true) {
            profiler.stop()
            tryWriteProfilingEvent()
            sdkCore.internalLogger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                { LOG_LAUNCH_PROFILING_STOPPED_AT_TTID }
            )
        }
    }

    override fun onContextUpdate(featureName: String, context: Map<String, Any?>) {
        if (featureName != Feature.RUM_FEATURE_NAME) return
        val rumContext = context.rumContext()
        when {
            rumContext == null || rumContext.sessionId == RumSessionConstants.EMPTY_RUM_SESSION_ID -> {
                profiler.setTriggersEnabled(appContext, false)
            }

            rumContext.sessionId == lastSeenRumSessionId -> {
                profiler.setTriggersEnabled(appContext, rumContext.sessionState == RumSessionState.TRACKED)
            }

            else -> {
                onNewRumSession(rumContext)
            }
        }
    }

    private fun onNewRumSession(rumContext: RumContext) {
        val sessionId = rumContext.sessionId
        val sampleRate = rumContext.sessionSampleRate
        val isTracked = rumContext.sessionState == RumSessionState.TRACKED
        // Publish the new session and retire the previous session's quota check and queued trigger
        // profiles atomically: a trigger profile of the new session can't be queued, nor its quota
        // check started, until the previous session's state is gone.
        val (isLaunchSession, previousSessionTriggerProfiles) = synchronized(quotaSessionLock) {
            lastSeenRumSessionId = sessionId
            quotaChecker.reset()
            lastQuotaResult = null
            continuousProfilingScheduler?.lastQuotaResult = null
            if (launchSessionId == null && isLaunchProfilingActive) {
                launchSessionId = sessionId
                isLaunchSessionTracked = isTracked
            }
            (launchSessionId == sessionId) to drainTriggerProfilesAwaitingQuota()
        }
        profiler.setTriggersEnabled(appContext, isTracked)
        continuousProfilingScheduler?.onRumSessionRenewed(
            sessionId = sessionId,
            rumSessionSampleRate = sampleRate
        )
        previousSessionTriggerProfiles.forEach {
            dropTriggerProfile(it, LOG_TRIGGER_PROFILING_DROPPED_SESSION_ENDED)
        }
        val shouldCheckQuota = continuousProfilingScheduler?.currentSessionSampled == true ||
            isLaunchSession ||
            profiler.isOomTriggerRegistered
        if (isTracked && shouldCheckQuota) {
            checkQuotaIfCurrentSession(sessionId)
        }
        // A held launch profile can be decided now: its session is untracked, or has just ended.
        tryWritePendingLaunchProfile()
    }

    override fun onProfilingStatusChange(isRunning: Boolean) {
        updateContextState { it.copy(isProfilerRunning = isRunning) }
    }

    @Suppress("ReturnCount")
    private fun tryWriteProfilingEvent() {
        val result = perfettoResult ?: return
        when (result.startReason) {
            ProfilingStartReason.APPLICATION_LAUNCH -> tryWriteLaunchProfile(result)

            ProfilingStartReason.CONTINUOUS -> {
                val scheduler = continuousProfilingScheduler ?: return
                scheduler.onActiveWindowEnded()
                perfettoResult = null
                val snapshot = pendingRumEvents.drain()
                if (ProfileType.HEAP_PROFILE in result.profileTypes) {
                    val memoryWarningEvents = snapshot.memoryWarningEvents
                    dataWriter.writeHeapProfile(
                        profilingResult = result,
                        memoryWarningEvents = memoryWarningEvents
                    )
                    if (memoryWarningEvents.isEmpty()) {
                        logToUser(LOG_CONTINUOUS_HEAP_PROFILING_NOT_UPLOADED_NO_MEMORY_WARNINGS)
                    } else {
                        logToUser(
                            LOG_CONTINUOUS_HEAP_PROFILING_WRITTEN.format(
                                Locale.US,
                                memoryWarningEvents.size
                            )
                        )
                    }
                } else {
                    val longTasks = snapshot.longTasks
                    val anrEvents = snapshot.anrEvents
                    val vitalEvents = snapshot.vitalEvents
                    dataWriter.writeManualProfile(
                        profilingResult = result,
                        longTasks = longTasks,
                        anrEvents = anrEvents,
                        vitalEvents = vitalEvents
                    )
                    if (longTasks.isEmpty() && anrEvents.isEmpty() && vitalEvents.isEmpty()) {
                        logToUser(LOG_CONTINUOUS_PROFILING_NOT_UPLOADED_NO_RUM_EVENTS)
                    } else {
                        logToUser(
                            LOG_CONTINUOUS_PROFILING_WRITTEN.format(
                                Locale.US,
                                longTasks.size,
                                anrEvents.size
                            )
                        )
                    }
                }
            }

            ProfilingStartReason.RUM_OPERATION,
            ProfilingStartReason.ANR,
            ProfilingStartReason.OUT_OF_MEMORY,
            ProfilingStartReason.UNKNOWN -> Unit
        }
    }

    private fun tryWritePendingLaunchProfile() {
        perfettoResult
            ?.takeIf { it.startReason == ProfilingStartReason.APPLICATION_LAUNCH }
            ?.let(::tryWriteLaunchProfile)
    }

    private fun tryWriteLaunchProfile(result: PerfettoResult) {
        // The launch profile is judged by its own RUM session only: it waits for that session and
        // its quota decision (re-triggered by the session renewal or the quota callback), and is
        // dropped if the session is untracked or ends before the decision lands. The TTID event is
        // required as well.
        val dropMessage = synchronized(quotaSessionLock) {
            val quotaResult = launchSessionQuotaResult
            when {
                launchSessionId == null -> return
                !isLaunchSessionTracked -> LOG_LAUNCH_PROFILING_DROPPED_SESSION_NOT_TRACKED
                quotaResult != null -> if (quotaResult.decision == QuotaResult.Decision.DENIED) {
                    LOG_LAUNCH_PROFILING_DROPPED_QUOTA_DENIED.format(Locale.US, quotaResult.reason.rawValue)
                } else {
                    null
                }
                launchSessionId != lastSeenRumSessionId -> LOG_LAUNCH_PROFILING_DROPPED_SESSION_ENDED
                else -> return
            }
        }
        if (isTtidVitalReceived.get() && !isTtidProfileSent.getAndSet(true)) {
            isLaunchProfilingActive = false
            if (dropMessage != null) {
                logToUser(dropMessage)
                fileDeleteSafe(result.resultFilePath, sdkCore.internalLogger)
                pendingRumEvents.clear()
            } else {
                val (longTasks, anrEvents, vitalEvents) = pendingRumEvents.drain()
                dataWriter.writeManualProfile(
                    profilingResult = result,
                    longTasks = longTasks,
                    anrEvents = anrEvents,
                    vitalEvents = vitalEvents
                )
            }
            // Clear the consumed result so a later quota callback can't re-trigger a write.
            perfettoResult = null
            continuousProfilingScheduler?.onAppLaunchProfilingComplete()
        }
    }

    private fun logToUser(message: String) {
        sdkCore.internalLogger.log(
            level = InternalLogger.Level.DEBUG,
            target = InternalLogger.Target.USER,
            messageBuilder = {
                message
            }
        )
    }

    private fun createPendingTriggerProfileStorage(
        executor: ScheduledExecutorService
    ): PendingTriggerProfiles {
        return PendingTriggerProfileStorage(
            appContext = appContext,
            executor = executor,
            timeProvider = sdkCore.timeProvider,
            internalLogger = sdkCore.internalLogger,
            callback = object : PendingTriggerProfileStorage.Callback {
                override fun onMatch(result: PerfettoResult, event: ProfilerEvent) {
                    when (event) {
                        is ProfilerEvent.RumAnrEvent -> onTriggerProfileMatched(
                            TriggerProfile(result, event.id, event.rumContext)
                        )

                        // OOM matches are persisted by PendingTriggerProfileStorage and written on the next launch.
                        is ProfilerEvent.RumOomErrorEvent,
                        is ProfilerEvent.RumMemoryWarningEvent,
                        ProfilerEvent.TTIDNotTracked,
                        is ProfilerEvent.RumLongTaskEvent,
                        is ProfilerEvent.RumVitalEvent -> Unit
                    }
                }

                override fun onDeferredOomProfileReady() {
                    // Matched right away instead of waiting for yet another launch to write it.
                    dispatchPendingOomProfileWrite()
                }

                override fun isSessionQuotaDenied(sessionId: String): Boolean {
                    return this@ProfilingFeature.isSessionQuotaDenied(sessionId)
                }
            }
        )
    }

    private fun isSessionQuotaDenied(sessionId: String): Boolean {
        return synchronized(quotaSessionLock) {
            sessionId == lastSeenRumSessionId && lastQuotaResult?.decision == QuotaResult.Decision.DENIED
        }
    }

    private fun dispatchPendingOomProfileWrite() {
        profiler.scheduledExecutorService.executeSafe(
            OPERATION_WRITE_PENDING_OOM_PROFILE,
            sdkCore.internalLogger
        ) {
            writePendingOomProfile()
        }
    }

    /**
     * Writes the OOM profile left behind by a previous process to SDK batch storage, if there is
     * one. The trace file is still where the platform profiler wrote it; only the few values
     * needed to describe it were persisted, because the process that captured it had no memory to
     * spare.
     */
    private fun writePendingOomProfile() {
        val pending = ProfilingStorage.getPendingOomProfile(appContext) ?: return
        // Clear before writing: if the batch write itself fails, this costs one profile rather than
        // retrying the same pending profile on every subsequent launch.
        ProfilingStorage.removePendingOomProfile(appContext)
        val ageMs = sdkCore.timeProvider.getDeviceTimestampMillis() - pending.startMs
        val perfettoResult = PerfettoResult(
            start = pending.startMs,
            startReason = ProfilingStartReason.OUT_OF_MEMORY,
            end = pending.endMs,
            resultFilePath = pending.resultFilePath,
            profileTypes = listOf(ProfileType.HEAP_HISTOGRAM),
            bootNtpOffsetNs = pending.bootNtpOffsetNs
        )
        if (ageMs >= PendingTriggerProfileStorage.PENDING_OOM_PROFILE_MAX_AGE_MS) {
            logToUser(LOG_PENDING_OOM_PROFILE_EXPIRED)
            fileDeleteSafe(perfettoResult.resultFilePath, sdkCore.internalLogger)
            return
        }
        // The quota of the session that hit the OOM was checked before persisting this profile: the
        // decision of the session running now doesn't apply to it. When that decision was not known
        // yet, the profile is written, as when the quota check fails.
        // TODO RUM-3832 Pending OOM profiles replayed on a later launch currently use the current
        // launch's DatadogContext (version / appBuildId) instead of the originating run's build
        // attribution.
        dataWriter.writeTriggerProfile(
            perfettoResult = perfettoResult,
            rumErrorId = pending.rumErrorId,
            rumContext = pending.rumContext
        )
    }

    internal fun propagateQuotaResult(sessionId: String, result: QuotaResult) {
        // The session check, storing the result and taking the trigger profiles waiting for it happen
        // atomically: a result for a past session is discarded, and a session renewal can't slip in
        // between and have its own profiles resolved with this result.
        val triggerProfiles = synchronized(quotaSessionLock) {
            if (sessionId != lastSeenRumSessionId) return
            lastQuotaResult = result
            continuousProfilingScheduler?.lastQuotaResult = result
            if (sessionId == launchSessionId) {
                launchSessionQuotaResult = result
            }
            drainTriggerProfilesAwaitingQuota()
        }
        val isDenied = result.decision == QuotaResult.Decision.DENIED
        updateContextState {
            it.copy(
                quotaDeniedReason = result.reason.takeIf { isDenied },
                quotaDeniedSessionId = sessionId.takeIf { isDenied }
            )
        }
        tryWritePendingLaunchProfile()
        triggerProfiles.forEach { writeOrDropTriggerProfile(it, result) }
    }

    private fun onTriggerProfileMatched(triggerProfile: TriggerProfile) {
        val sessionId = triggerProfile.rumContext.sessionId
        // Read under the lock so the session and its quota decision belong together and a session
        // renewal can't slip in before the profile is queued: the queue only ever holds profiles of
        // the current session.
        val (isCurrentSession, quotaResult) = synchronized(quotaSessionLock) {
            val isCurrent = sessionId == lastSeenRumSessionId
            val result = lastQuotaResult
            if (isCurrent && result == null) {
                triggerProfilesAwaitingQuota.add(triggerProfile)
            }
            isCurrent to result
        }
        when {
            // The current session's decision doesn't apply to a past session's profile, and
            // checking the past session would cancel the current session's check.
            !isCurrentSession -> dropTriggerProfile(triggerProfile, LOG_TRIGGER_PROFILING_DROPPED_SESSION_ENDED)

            quotaResult != null -> writeOrDropTriggerProfile(triggerProfile, quotaResult)

            else -> {
                // The profile is resolved when the decision lands: it was queued while the decision
                // was missing, under the same lock propagateQuotaResult takes it from the queue.
                checkQuotaIfCurrentSession(sessionId)
            }
        }
    }

    private fun checkQuotaIfCurrentSession(sessionId: String) {
        sdkCore.getFeature(Feature.PROFILING_FEATURE_NAME)?.withContext { datadogContext ->
            // withContext runs asynchronously: the session may have been renewed in the meantime,
            // and checking a past session would cancel the current session's check or leak its
            // result into the current session.
            synchronized(quotaSessionLock) {
                if (sessionId == lastSeenRumSessionId) {
                    quotaChecker.checkAsync(sessionId, datadogContext)
                }
            }
        }
    }

    private fun dropTriggerProfilesAwaitingQuota() {
        drainTriggerProfilesAwaitingQuota().forEach {
            dropTriggerProfile(it, LOG_TRIGGER_PROFILING_DROPPED_SESSION_ENDED)
        }
    }

    private fun drainTriggerProfilesAwaitingQuota(): List<TriggerProfile> {
        return synchronized(quotaSessionLock) {
            triggerProfilesAwaitingQuota.toList().also { triggerProfilesAwaitingQuota.clear() }
        }
    }

    private fun writeOrDropTriggerProfile(triggerProfile: TriggerProfile, quotaResult: QuotaResult?) {
        if (quotaResult?.decision == QuotaResult.Decision.DENIED) {
            dropTriggerProfile(
                triggerProfile,
                LOG_TRIGGER_PROFILING_DROPPED_QUOTA_DENIED.format(Locale.US, quotaResult.reason.rawValue)
            )
        } else {
            dataWriter.writeTriggerProfile(
                perfettoResult = triggerProfile.result,
                rumErrorId = triggerProfile.rumErrorId,
                rumContext = triggerProfile.rumContext
            )
        }
    }

    private fun dropTriggerProfile(triggerProfile: TriggerProfile, message: String) {
        logToUser(message)
        fileDeleteSafe(triggerProfile.result.resultFilePath, sdkCore.internalLogger)
    }

    private fun updateContextState(update: (ProfilingContext) -> ProfilingContext) {
        sdkCore.updateFeatureContext(Feature.PROFILING_FEATURE_NAME) { context ->
            contextState = update(contextState)
            context[FeatureContextKeys.PROFILING_CONTEXT] = contextState
        }
    }

    private fun isRecordingProfile(): Boolean {
        return isLaunchProfilingActive || continuousProfilingScheduler?.isActive == true
    }

    private data class TriggerProfile(
        val result: PerfettoResult,
        val rumErrorId: String,
        val rumContext: ProfilingRumContext
    )

    companion object {

        private const val UNSUPPORTED_EVENT_TYPE =
            "Profiling feature received an event of unsupported type=%s."
        private const val LOG_LAUNCH_PROFILING_STOPPED_AT_TTID =
            "Launch profiling stopped at TTID."
        private const val LOG_CONTINUOUS_PROFILING_NOT_UPLOADED_NO_RUM_EVENTS =
            "Continuous profiling result not uploaded: no pending RUM events."
        private const val LOG_CONTINUOUS_PROFILING_WRITTEN =
            "Continuous profiling result written: %d long task(s), %d ANR event(s)."
        internal const val LOG_CONTINUOUS_HEAP_PROFILING_NOT_UPLOADED_NO_MEMORY_WARNINGS =
            "Continuous heap profiling result not uploaded: no pending memory warning events."
        internal const val LOG_CONTINUOUS_HEAP_PROFILING_WRITTEN =
            "Continuous heap profiling result written: %d memory warning event(s)."
        internal const val QUOTA_CHECK_TIMEOUT_MS = 5_000L
        private const val QUOTA_EXECUTOR_CONTEXT = "profiling-quota"
        internal const val LOG_LAUNCH_PROFILING_DROPPED_QUOTA_DENIED =
            "Launch profiling dropped: quota denied (reason=%s)."
        internal const val LOG_LAUNCH_PROFILING_DROPPED_SESSION_NOT_TRACKED =
            "Launch profiling dropped: RUM session not tracked."
        internal const val LOG_LAUNCH_PROFILING_DROPPED_SESSION_ENDED =
            "Launch profiling dropped: RUM session ended before quota decision."
        internal const val LOG_TRIGGER_PROFILING_DROPPED_QUOTA_DENIED =
            "Trigger profile dropped: quota denied (reason=%s)."
        internal const val LOG_TRIGGER_PROFILING_DROPPED_SESSION_ENDED =
            "Trigger profile dropped: RUM session ended before quota decision."
        internal const val LOG_PENDING_OOM_PROFILE_EXPIRED =
            "Out of memory profile from a previous run dropped: too old to write."
        private const val OPERATION_WRITE_PENDING_OOM_PROFILE = "write_pending_oom_profile"
    }
}
