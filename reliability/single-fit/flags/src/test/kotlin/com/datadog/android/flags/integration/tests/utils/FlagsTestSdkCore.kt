/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration.tests.utils

import com.datadog.android.api.InternalLogger
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.core.stub.StubScheduledExecutorService
import com.datadog.android.internal.time.TimeProvider
import java.util.concurrent.ScheduledExecutorService

/**
 * A Flags layer over [StubSDKCore]: a clock that the test moves, scheduled executors on that clock, and the
 * USER messages that the SDK logs.
 *
 * Add core behavior that only Flags tests need here, not in `reliability/stub-core`. Change
 * `reliability/stub-core` only when the stub differs from the real core for all features.
 *
 * @param stubCore the core that handles everything this class does not override
 * @param startElapsedRealtimeMs the initial value of [elapsedRealtimeMs]
 */
internal class FlagsTestSdkCore(
    private val stubCore: StubSDKCore,
    startElapsedRealtimeMs: Long
) : InternalSdkCore by stubCore {

    /** The elapsed realtime and the clock of the scheduled executors, in milliseconds. */
    var elapsedRealtimeMs: Long = startElapsedRealtimeMs

    /** The offset of the device clock from [elapsedRealtimeMs], in milliseconds. Only the device clock moves. */
    var deviceClockOffsetMs: Long = 0L

    /** The messages that the SDK logged to [InternalLogger.Target.USER]. */
    val userMessages: MutableList<String> = mutableListOf()

    private val scheduledExecutors = mutableListOf<StubScheduledExecutorService>()

    override val internalLogger: InternalLogger = object : InternalLogger by stubCore.internalLogger {
        override fun log(
            level: InternalLogger.Level,
            target: InternalLogger.Target,
            messageBuilder: () -> String,
            throwable: Throwable?,
            onlyOnce: Boolean,
            additionalProperties: Map<String, Any?>?
        ) {
            if (target == InternalLogger.Target.USER) userMessages += messageBuilder()
            stubCore.internalLogger.log(level, target, messageBuilder, throwable, onlyOnce, additionalProperties)
        }
    }

    override val timeProvider: TimeProvider = object : TimeProvider by stubCore.timeProvider {
        override fun getDeviceTimestampMillis() = elapsedRealtimeMs + deviceClockOffsetMs
        override fun getDeviceElapsedRealtimeMillis() = elapsedRealtimeMs
    }

    override fun createScheduledExecutorService(executorContext: String): ScheduledExecutorService {
        return StubScheduledExecutorService(executorContext) { elapsedRealtimeMs }.also { scheduledExecutors += it }
    }

    /**
     * Moves [elapsedRealtimeMs] and runs the tasks that are due on the scheduled executors of this core.
     * @param deltaMs the duration to add, in milliseconds
     */
    fun advanceClock(deltaMs: Long) {
        elapsedRealtimeMs += deltaMs
        scheduledExecutors.toList().forEach { it.runDueTasks() }
    }
}
