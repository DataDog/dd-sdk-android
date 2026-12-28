/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.thread

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.RejectionAwareCallback
import com.datadog.android.internal.thread.NamedExecutionUnit
import com.datadog.android.internal.thread.NamedRunnable

/** A queued write owns either its action or its rejection, including silent queue eviction. */
internal class DiscardableRunnable(
    operationName: String,
    action: () -> Unit,
    onRejected: () -> Unit
) : Runnable, NamedExecutionUnit {
    override val name: String = NamedRunnable(operationName, Runnable {}).name
    private var action: (() -> Unit)? = action
    private var onRejected: (() -> Unit)? = onRejected

    override fun run() {
        val selected = synchronized(this) {
            action.also {
                action = null
                onRejected = null
            }
        }
        selected?.invoke()
    }

    fun reject() {
        val selected = synchronized(this) {
            onRejected.also {
                action = null
                onRejected = null
            }
        }
        selected?.invoke()
    }
}

@Suppress("TooGenericExceptionCaught") // Optional callback implemented outside core; fatal VM errors propagate.
internal fun RejectionAwareCallback.notifyRejected(logger: InternalLogger) {
    try {
        onRejected()
    } catch (e: Exception) {
        logRejectionFailure(logger, e)
    } catch (e: LinkageError) {
        logRejectionFailure(logger, e)
    } catch (e: AssertionError) {
        logRejectionFailure(logger, e)
    }
}

private fun logRejectionFailure(logger: InternalLogger, error: Throwable) {
    logger.log(
        InternalLogger.Level.ERROR,
        InternalLogger.Target.USER,
        { "A rejected write callback threw an exception" },
        error,
        onlyOnce = true
    )
}
