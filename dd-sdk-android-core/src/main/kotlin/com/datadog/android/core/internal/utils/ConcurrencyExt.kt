/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.utils

import androidx.annotation.CheckResult
import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.CoreFeature
import com.datadog.android.core.internal.thread.BackPressureExecutorService
import com.datadog.android.core.internal.thread.ObservableLinkedBlockingQueue
import com.datadog.android.internal.thread.NamedRunnable
import com.datadog.android.lint.InternalApi
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal const val ERROR_TASK_REJECTED = "Unable to schedule %s task on the executor"
internal const val ERROR_FUTURE_GET_FAILED = "Unable to get result of the %s task"

/**
 * Executes [Runnable] without throwing [RejectedExecutionException] if it cannot be accepted
 * for execution.
 *
 * @param operationName Name of the task.
 * @param internalLogger Internal logger.
 * @param runnable Task to run.
 */
@InternalApi
fun Executor.executeSafe(
    operationName: String,
    internalLogger: InternalLogger,
    runnable: Runnable
) {
    try {
        // not the cleanest approach, but the least invasive considering code changes scope
        val wrappedRunnable = if (isWithNamedExecutionUnits && runnable !is NamedRunnable) {
            NamedRunnable(operationName, runnable)
        } else {
            runnable
        }
        @Suppress("UnsafeThirdPartyFunctionCall") // NPE cannot happen here
        execute(wrappedRunnable)
    } catch (e: RejectedExecutionException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            { ERROR_TASK_REJECTED.format(Locale.US, operationName) },
            e
        )
    }
}

/**
 * Executes [Runnable] without throwing [RejectedExecutionException] if it cannot be accepted
 * for execution.
 *
 * @param operationName Name of the task.
 * @param delay Task scheduling delay.
 * @param unit Delay unit.
 * @param internalLogger Internal logger.
 * @param runnable Task to run.
 */
@InternalApi
fun ScheduledExecutorService.scheduleSafe(
    operationName: String,
    delay: Long,
    unit: TimeUnit,
    internalLogger: InternalLogger,
    runnable: Runnable
): ScheduledFuture<*>? {
    return try {
        @Suppress("UnsafeThirdPartyFunctionCall") // NPE cannot happen here
        schedule(runnable, delay, unit)
    } catch (e: RejectedExecutionException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            { ERROR_TASK_REJECTED.format(Locale.US, operationName) },
            e
        )
        null
    }
}

/**
 * Submit [Runnable] without throwing [RejectedExecutionException] if it cannot be accepted
 * for execution.
 *
 * @param operationName Name of the task.
 * @param internalLogger Internal logger.
 * @param runnable Task to run.
 */
@InternalApi
@CheckResult
fun ExecutorService.submitSafe(
    operationName: String,
    internalLogger: InternalLogger,
    runnable: Runnable
): Future<*>? {
    return try {
        @Suppress("UnsafeThirdPartyFunctionCall") // NPE cannot happen here
        submit(runnable)
    } catch (e: RejectedExecutionException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            { ERROR_TASK_REJECTED.format(Locale.US, operationName) },
            e
        )
        null
    }
}

/**
 * Submit [Callable] without throwing [RejectedExecutionException] if it cannot be accepted
 * for execution.
 *
 * @param T Task result type.
 * @param operationName Name of the task.
 * @param internalLogger Internal logger.
 * @param callable Task to run.
 */
@InternalApi
@CheckResult
fun <T> ExecutorService.submitSafe(
    operationName: String,
    internalLogger: InternalLogger,
    callable: Callable<T>
): Future<T>? {
    return try {
        @Suppress("UnsafeThirdPartyFunctionCall") // NPE cannot happen here
        submit(callable)
    } catch (e: RejectedExecutionException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            { ERROR_TASK_REJECTED.format(Locale.US, operationName) },
            e
        )
        null
    }
}

/**
 * Schedules [callable] on the context thread and returns its [Future]. When already on the context
 * thread, runs it right away and returns the completed [Future]: queuing it would let a caller that
 * waits on the result (e.g. a context update receiver reading the context) block the only thread
 * that can run it.
 *
 * @param T Task result type.
 * @param operationName Name of the task.
 * @param internalLogger Internal logger.
 * @param callable Task to run.
 */
@CheckResult
internal fun <T> CoreFeature.submitOnContextThread(
    operationName: String,
    internalLogger: InternalLogger,
    callable: Callable<T>
): Future<T>? {
    return if (isOnContextThread()) {
        @Suppress("UnsafeThirdPartyFunctionCall") // the callable is never null
        FutureTask(callable).also { it.run() }
    } else {
        contextExecutorService.submitSafe(operationName, internalLogger, callable)
    }
}

/**
 * Safely unwraps [Future] result without throwing any exception.
 *
 * @param T Task result type.
 * @param operationName Name of the task.
 * @param internalLogger Internal logger.
 */
@InternalApi
fun <T> Future<T>.getSafe(
    operationName: String,
    internalLogger: InternalLogger
): T? {
    return try {
        get()
    } catch (e: InterruptedException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            { ERROR_FUTURE_GET_FAILED.format(Locale.US, operationName) },
            e
        )
        null
    } catch (e: CancellationException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            { ERROR_FUTURE_GET_FAILED.format(Locale.US, operationName) },
            e
        )
        null
    } catch (e: ExecutionException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            { ERROR_FUTURE_GET_FAILED.format(Locale.US, operationName) },
            e
        )
        null
    }
}

/**
 * Safely unwraps [Future] result with a timeout without throwing any exception.
 *
 * @param T Task result type.
 * @param operationName Name of the task.
 * @param timeout Maximum time to wait.
 * @param unit Time unit of the timeout.
 * @param internalLogger Internal logger.
 */
@InternalApi
fun <T> Future<T>.getSafe(
    operationName: String,
    timeout: Long,
    unit: TimeUnit,
    internalLogger: InternalLogger
): T? {
    return try {
        @Suppress("UnsafeThirdPartyFunctionCall") // timeout args are caller-controlled
        get(timeout, unit)
    } catch (e: InterruptedException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            { ERROR_FUTURE_GET_FAILED.format(Locale.US, operationName) },
            e
        )
        null
    } catch (e: CancellationException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            { ERROR_FUTURE_GET_FAILED.format(Locale.US, operationName) },
            e
        )
        null
    } catch (e: ExecutionException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            { ERROR_FUTURE_GET_FAILED.format(Locale.US, operationName) },
            e
        )
        null
    } catch (e: TimeoutException) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            { ERROR_FUTURE_GET_FAILED.format(Locale.US, operationName) },
            e
        )
        null
    }
}

private val Executor.isWithNamedExecutionUnits: Boolean
    // BackPressureExecutorService is ThreadPoolExecutor + ObservableLinkedBlockingQueue anyway, but let's keep it
    // in case it changes in the future
    get() = (this is BackPressureExecutorService) ||
        (this is ThreadPoolExecutor && queue is ObservableLinkedBlockingQueue)
