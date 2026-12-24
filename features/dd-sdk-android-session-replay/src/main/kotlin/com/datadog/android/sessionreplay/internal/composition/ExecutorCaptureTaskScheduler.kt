/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.utils.scheduleSafe
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Expiry runs off the main looper so asynchronous generations can time out while UI is busy. */
internal class ExecutorCaptureTaskScheduler(
    private val executorService: ScheduledExecutorService,
    private val internalLogger: InternalLogger
) : CaptureTaskScheduler {
    override fun schedule(delayNs: Long, task: () -> Unit): CancellableCaptureWork {
        @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts nullable callbacks.
        val pending = AtomicReference<(() -> Unit)?>(task)
        val future = executorService.scheduleSafe(
            EXPIRY_CONTEXT,
            delayNs,
            TimeUnit.NANOSECONDS,
            internalLogger,
            Runnable {
                @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts null.
                val action = pending.getAndSet(null)
                action?.invoke()
            }
        ) ?: return CancellableCaptureWork.NONE
        return CancellableCaptureWork {
            @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts null.
            pending.set(null)
            // Do not cancel the Future: the SDK reports cancellation through afterExecute.
            // Its scheduled pool exposes removal, which unlinks work without executing that hook.
            if (executorService is ScheduledThreadPoolExecutor && future is Runnable) {
                executorService.remove(future)
            }
        }
    }

    override fun shutdown() {
        executorService.shutdownNow()
    }

    private companion object {
        const val EXPIRY_CONTEXT = "Session Replay composition generation expiry"
    }
}
