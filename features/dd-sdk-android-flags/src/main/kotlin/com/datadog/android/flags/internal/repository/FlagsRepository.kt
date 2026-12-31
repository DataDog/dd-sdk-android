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
     * [assignmentAuthorized] is true when [flags] were received with an assignment token. Such flags never replace a
     * request, so the default is true.
     */
    fun installFlagsAndContext(
        context: EvaluationContext,
        flags: Map<String, PrecomputedFlag>,
        obfuscation: FlagKeyObfuscation? = null,
        observeFullEvaluationData: Boolean = false,
        requestTime: RequestTime? = null,
        assignmentAuthorized: Boolean = true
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

    /**
     * Checks whether the served flags can replace a request for [context]: they are for this exact context and backend
     * configuration, younger than [refetchAfterMs] from their request, under expireAfter and staleAfter, not tied to an
     * assignment token, and not followed by an authorization rejection.
     */
    fun reusableFlags(context: EvaluationContext, refetchAfterMs: Long): FlagsReuse =
        FlagsReuse.Miss(FlagsReuse.Reason.NO_ELIGIBLE_CONFIGURATION)

    /** Keeps stored flags from replacing a request until new flags are installed, after an authorization rejection. */
    fun excludeFromReuse() = Unit

    /** Sets the action that runs after the persisted flags load, so their expireAfter timer can start. */
    fun setCachedFlagsListener(listener: () -> Unit) = Unit
}

internal data class FlagsAssignmentsSnapshot(val flags: Map<String, PrecomputedFlag>, val context: EvaluationContext)

/** The result of [FlagsRepository.reusableFlags]. Ages are in milliseconds from the request for the flags. */
internal sealed class FlagsReuse {
    data class Hit(val ageMs: Long) : FlagsReuse()

    data class Miss(val reason: Reason, val ageMs: Long? = null) : FlagsReuse()

    enum class Reason(val value: String) {
        CACHE_READ_TIMEOUT("cache_read_timeout"),
        NO_ELIGIBLE_CONFIGURATION("no_eligible_configuration"),
        ASSIGNMENT_TOKEN("assignment_token"),
        NO_FETCH_TIME("no_fetch_time"),
        TOO_OLD("too_old"),
        AGE_LIMIT("age_limit")
    }
}

internal fun interface FlagsInstallation {
    fun complete(onInstalled: () -> Unit)
}
