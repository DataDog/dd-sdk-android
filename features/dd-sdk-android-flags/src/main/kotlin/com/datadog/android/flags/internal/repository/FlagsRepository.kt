/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.repository

import com.datadog.android.flags.internal.model.FlagEvaluationSnapshot
import com.datadog.android.flags.internal.model.FlagKeyObfuscation
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.signing.VerifiedResponse
import com.datadog.android.flags.model.EvaluationContext

@Suppress("TooManyFunctions") // Reads, installation, retirement and each age limit are separate operations.
internal interface FlagsRepository {
    fun getEvaluationContext(): EvaluationContext?

    /**
     * Installs memory only. The caller must complete storage and notifications outside its locks.
     *
     * [requestTime] is when the SDK sent the request for [flags]; null uses the time of the installation.
     */
    fun installFlagsAndContext(
        context: EvaluationContext,
        flags: Map<String, PrecomputedFlag>,
        obfuscation: FlagKeyObfuscation? = null,
        observeFullEvaluationData: Boolean = false,
        requestTime: RequestTime? = null
    ): FlagsInstallation

    fun installSignedFlagsAndContext(
        context: EvaluationContext,
        flags: Map<String, PrecomputedFlag>,
        obfuscation: FlagKeyObfuscation?,
        proof: VerifiedResponse?,
        observeFullEvaluationData: Boolean,
        requestTime: RequestTime? = null
    ): FlagsInstallation? = installFlagsAndContext(context, flags, obfuscation, observeFullEvaluationData, requestTime)

    fun restoreVerifiedFlags(): FlagsInstallation? = null

    /**
     * Drops verified flags whose stale limit (their proof expiry, with expireVerifiedFlags) is at or before [now], the
     * expiry clock in unix seconds, so a later clock step cannot revive them.
     */
    fun retireVerifiedFlags(now: Long) = Unit

    /** Waits for initial persistence loading, up to the repository's timeout. Call without holding locks. */
    fun waitForPersistenceLoad()

    // Nonblocking snapshot. Missing flags retain their context from the same atomic state read.
    fun getEvaluationSnapshot(key: String): FlagEvaluationSnapshot?
    val firstFlags: FirstFlagsLatch

    /** True once a configuration is installed, including a valid configuration with zero flags. */
    fun hasConfiguration(): Boolean

    /** True when the installed configuration is for [context], including a valid configuration with zero flags. */
    fun hasConfigurationForContext(context: EvaluationContext): Boolean

    fun getAssignmentsSnapshot(): FlagsAssignmentsSnapshot?

    /** Applies expireAfter to the served flags. True when it retired them and no newer flags are installed. */
    fun isExpired(): Boolean = false

    /** Applies expireAfter like [isExpired] and returns the context of the retired flags, or null. */
    fun expiredContext(): EvaluationContext? = null

    /** Milliseconds until expireAfter retires the served flags; null without a limit or without flags. */
    fun expireAfterRemainingMs(): Long? = null

    /** Milliseconds until the served flags reach staleAfter (0 once they did); null without a limit or flags. */
    fun staleAfterRemainingMs(): Long? = null

    /** Sets the action that runs after the persisted flags load, so their expireAfter timer can start. */
    fun setCachedFlagsListener(listener: () -> Unit) = Unit
}

internal data class FlagsAssignmentsSnapshot(val flags: Map<String, PrecomputedFlag>, val context: EvaluationContext)

internal fun interface FlagsInstallation {
    fun complete(onInstalled: () -> Unit)
}
