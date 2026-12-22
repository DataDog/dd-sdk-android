/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.memory

import android.app.MemoryBudgetManager
import android.content.Context
import android.os.Build
import android.os.Looper
import androidx.annotation.RequiresApi
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.internal.utils.executeSafe
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.model.ErrorEvent
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RequiresApi(Build.VERSION_CODES_FULL.CINNAMON_BUN_2)
internal class RumMemoryOverBudgetMonitor(
    private val sdkCore: FeatureSdkCore,
    private val callbackLooper: Looper,
    private val executorService: ExecutorService
) : MemoryOverBudgetMonitor {

    private val registration = AtomicReference<Registration?>()
    private val lastEmissionElapsedTimeNs = AtomicLong(NEVER_EMITTED_NS)

    override fun register(appContext: Context) {
        if (registration.get() != null) {
            return
        }

        val manager = getMemoryBudgetManagerSafe(appContext) ?: return
        val listener = object : MemoryBudgetManager.OnOverBudgetListener {
            override fun onOverBudget(budgetBytes: Long) {
                executorService.executeSafe(MEMORY_OVER_BUDGET_OPERATION_NAME, sdkCore.internalLogger) {
                    onProcessOverBudget(manager, this, budgetBytes)
                }
            }
        }
        val newRegistration = Registration(manager, listener)
        if (registration.compareAndSet(null, newRegistration)) {
            lastEmissionElapsedTimeNs.set(NEVER_EMITTED_NS)
            registerListenerWithCleanup(newRegistration)
        }
    }

    override fun unregister() {
        val current = registration.getAndSet(null) ?: return
        lastEmissionElapsedTimeNs.set(NEVER_EMITTED_NS)
        unregisterListenerSafe(current.manager, current.listener)
    }

    private fun registerListenerWithCleanup(newRegistration: Registration) {
        val registered = try {
            newRegistration.manager.registerProcessOverBudgetListener(callbackLooper, newRegistration.listener)
            true
        } catch (e: IllegalStateException) {
            logWarning(REGISTER_LISTENER_ERROR_MESSAGE, e)
            false
        } catch (e: SecurityException) {
            logWarning(REGISTER_LISTENER_ERROR_MESSAGE, e)
            false
        }

        if (!registered) {
            registration.compareAndSet(newRegistration, null)
        } else if (registration.get() !== newRegistration) {
            unregisterListenerSafe(newRegistration.manager, newRegistration.listener)
        }
    }

    private fun onProcessOverBudget(
        manager: MemoryBudgetManager,
        listener: MemoryBudgetManager.OnOverBudgetListener,
        callbackBudgetBytes: Long
    ) {
        if (registration.get()?.listener !== listener) {
            return
        }

        val nowElapsedTimeNs = sdkCore.timeProvider.getDeviceElapsedTimeNanos()
        if (!tryClaimEmissionSlot(nowElapsedTimeNs)) {
            return
        }

        val usageBytes = readProcessCurrentUsageBytesSafe(manager)
        val budgetBytes = readProcessBudgetBytesSafe(manager, callbackBudgetBytes)

        val attributes = mutableMapOf<String, Any?>(
            RumAttributes.INTERNAL_ERROR_CATEGORY to ErrorEvent.Category.MEMORY_WARNING
        )
        if (budgetBytes != null) {
            attributes[RumAttributes.INTERNAL_ERROR_MEMORY_BUDGET_BYTES] = budgetBytes
        }
        if (usageBytes != null) {
            attributes[RumAttributes.INTERNAL_ERROR_MEMORY_USAGE_BYTES] = usageBytes
        }

        GlobalRumMonitor.get(sdkCore).addError(
            buildErrorMessage(usageBytes, budgetBytes),
            RumErrorSource.SOURCE,
            null,
            attributes
        )
    }

    private fun buildErrorMessage(usageBytes: Long?, budgetBytes: Long?): String {
        return when {
            usageBytes != null && budgetBytes != null ->
                "$MEMORY_OVER_BUDGET_ERROR_MESSAGE (usage: $usageBytes bytes, budget: $budgetBytes bytes)"
            usageBytes != null ->
                "$MEMORY_OVER_BUDGET_ERROR_MESSAGE (usage: $usageBytes bytes)"
            budgetBytes != null ->
                "$MEMORY_OVER_BUDGET_ERROR_MESSAGE (budget: $budgetBytes bytes)"
            else ->
                MEMORY_OVER_BUDGET_ERROR_MESSAGE
        }
    }

    private fun getMemoryBudgetManagerSafe(appContext: Context): MemoryBudgetManager? {
        var error: Throwable? = null
        val manager = try {
            appContext.getSystemService(MemoryBudgetManager::class.java)
        } catch (e: LinkageError) {
            error = e
            null
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            error = e
            null
        }
        if (manager == null) {
            logWarning(MEMORY_BUDGET_MANAGER_UNAVAILABLE_MESSAGE, error)
        }
        return manager
    }

    private fun unregisterListenerSafe(
        manager: MemoryBudgetManager,
        listener: MemoryBudgetManager.OnOverBudgetListener
    ) {
        try {
            manager.unregisterProcessOverBudgetListener(listener)
        } catch (e: IllegalStateException) {
            logWarning(UNREGISTER_LISTENER_ERROR_MESSAGE, e)
        } catch (e: SecurityException) {
            logWarning(UNREGISTER_LISTENER_ERROR_MESSAGE, e)
        }
    }

    private fun readProcessCurrentUsageBytesSafe(manager: MemoryBudgetManager): Long? {
        return try {
            manager.processCurrentUsageBytes
        } catch (e: UnsupportedOperationException) {
            logWarning(READ_USAGE_ERROR_MESSAGE, e)
            null
        } catch (e: SecurityException) {
            logWarning(READ_USAGE_ERROR_MESSAGE, e)
            null
        } catch (e: NumberFormatException) {
            logWarning(READ_USAGE_ERROR_MESSAGE, e)
            null
        }
    }

    private fun readProcessBudgetBytesSafe(
        manager: MemoryBudgetManager,
        callbackBudgetBytes: Long
    ): Long? {
        if (isValidBudgetBytes(callbackBudgetBytes)) {
            return callbackBudgetBytes
        }

        val managerBudgetBytes = try {
            manager.processBudgetBytes
        } catch (e: UnsupportedOperationException) {
            logWarning(READ_BUDGET_ERROR_MESSAGE, e)
            null
        } catch (e: SecurityException) {
            logWarning(READ_BUDGET_ERROR_MESSAGE, e)
            null
        }

        return managerBudgetBytes?.takeIf { isValidBudgetBytes(it) }
    }

    private fun tryClaimEmissionSlot(nowElapsedTimeNs: Long): Boolean {
        while (true) {
            val previousElapsedTimeNs = lastEmissionElapsedTimeNs.get()
            if (previousElapsedTimeNs != NEVER_EMITTED_NS &&
                nowElapsedTimeNs - previousElapsedTimeNs < DEFAULT_COOLDOWN_DURATION_NS
            ) {
                return false
            }
            if (lastEmissionElapsedTimeNs.compareAndSet(previousElapsedTimeNs, nowElapsedTimeNs)) {
                return true
            }
        }
    }

    private fun isValidBudgetBytes(bytes: Long): Boolean {
        return bytes != MemoryBudgetManager.LIMIT_IS_DISABLED && bytes >= 0L
    }

    private fun logWarning(message: String, throwable: Throwable?) {
        sdkCore.internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            { message },
            throwable,
            onlyOnce = true
        )
    }

    private data class Registration(
        val manager: MemoryBudgetManager,
        val listener: MemoryBudgetManager.OnOverBudgetListener
    )

    internal companion object {
        private const val NEVER_EMITTED_NS = Long.MIN_VALUE
        internal val DEFAULT_COOLDOWN_DURATION_NS = TimeUnit.SECONDS.toNanos(60L)
        internal const val MEMORY_OVER_BUDGET_OPERATION_NAME = "Rum memory over-budget"
        internal const val MEMORY_OVER_BUDGET_ERROR_MESSAGE = "Process exceeded memory budget"
        internal const val MEMORY_BUDGET_MANAGER_UNAVAILABLE_MESSAGE =
            "MemoryBudgetManager system service is unavailable."
        internal const val REGISTER_LISTENER_ERROR_MESSAGE =
            "Failed to register MemoryBudgetManager process over-budget listener."
        internal const val UNREGISTER_LISTENER_ERROR_MESSAGE =
            "Failed to unregister MemoryBudgetManager process over-budget listener."
        internal const val READ_USAGE_ERROR_MESSAGE =
            "Failed to read process current memory usage from MemoryBudgetManager."
        internal const val READ_BUDGET_ERROR_MESSAGE =
            "Failed to read process memory budget from MemoryBudgetManager."
    }
}
