/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.repository

import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.internal.aggregation.EvaluationTargetingKey
import com.datadog.android.flags.internal.model.FlagEvaluationSnapshot
import com.datadog.android.flags.internal.model.FlagKeyObfuscation
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.signing.ResponseSigningState
import com.datadog.android.flags.internal.signing.VerifiedResponse
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.ResolutionReason
import java.util.concurrent.atomic.AtomicReference

/**
 * The verified snapshot stays in memory only. In observe mode, an accepted response without a proof clears it, so
 * a later failed refresh does not restore it. In required mode, [expireAfter] and
 * [staleAfter] apply to the verified flags in memory. In the other modes, the ordinary repository applies them.
 */
@Suppress("TooManyFunctions") // Each read, install and age limit of the served flags is one function.
internal class SigningFlagsRepository(
    private val ordinaryFactory: (String) -> FlagsRepository,
    private val signing: ResponseSigningState,
    private val deliverFirstFlags: (Runnable) -> Unit,
    private val expireAfter: AgeLimit = AgeLimit.NONE,
    private val staleAfter: AgeLimit = AgeLimit.NONE
) : FlagsRepository {
    private data class VerifiedFlags(
        val context: EvaluationContext,
        val flags: Map<String, PrecomputedFlag>,
        val obfuscation: FlagKeyObfuscation?,
        val proof: VerifiedResponse,
        val observeFullEvaluationData: Boolean,
        val requestTime: RequestTime?,
        val receivedElapsedMs: Long
    ) {
        val telemetryTargetingKey = EvaluationTargetingKey.create(context.targetingKey, observeFullEvaluationData)
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts a nullable snapshot.
    private val verified = AtomicReference<VerifiedFlags?>(null)

    // The context of the verified flags that expireAfter retired; a new verified response clears it.
    @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts a nullable context.
    private val retiredContext = AtomicReference<EvaluationContext?>(null)
    private var cachedFlagsListener: (() -> Unit)? = null
    private val required = signing.configuration.mode == ResponseSigningMode.REQUIRED
    private val keepExpired = required && !signing.configuration.expireVerifiedFlags
    override val firstFlags = FirstFlagsLatch()
    private val empty = NoOpFlagsRepository()
    private var ordinaryScope: String? = null
    private var scopedOrdinary: FlagsRepository = empty

    private fun ordinary(): FlagsRepository = synchronized(signing.lock) {
        val scope = signing.currentScope()
        if (required || scope == null) return empty
        if (ordinaryScope != scope) {
            scopedOrdinary = ordinaryFactory(scope)
            ordinaryScope = scope
            cachedFlagsListener?.let { scopedOrdinary.setCachedFlagsListener(it) }
            scopedOrdinary.firstFlags.whenComplete { keys ->
                synchronized(signing.lock) {
                    if (signing.currentScope() == scope) firstFlags.complete(keys, deliverFirstFlags)
                }
            }
        }
        scopedOrdinary
    }

    override fun waitForPersistenceLoad() = ordinary().waitForPersistenceLoad()

    // By default, required mode keeps serving the last verified flags after proof expiry; the client reports Stale.
    // expireAfter, when set, limits their age from the request.
    private fun current(): VerifiedFlags? {
        verified.get()?.let { state ->
            retireVerifiedFlags(signing.expiryNow(state.proof))
            @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts a nullable snapshot.
            if (expireAfter.isPast(state.receivedElapsedMs) && verified.compareAndSet(state, null)) {
                retiredContext.set(state.context)
            }
        }
        return verified.get()?.takeIf { signing.permits(it.context, it.proof, allowStale = keepExpired) }
    }

    // With expireVerifiedFlags, a snapshot retired at proof expiry stays retired: only a new verified response serves
    // flags again.
    override fun retireVerifiedFlags(now: Long) {
        if (!required || keepExpired) return
        val state = verified.get() ?: return
        if (state.proof.expiresAt <= now) {
            @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts a nullable snapshot.
            verified.compareAndSet(state, null)
        }
    }

    override fun isExpired(): Boolean = expiredContext() != null

    override fun expiredContext(): EvaluationContext? = if (required) {
        if (current() == null && verified.get() == null) retiredContext.get() else null
    } else {
        ordinary().expiredContext()
    }

    override fun expireAfterRemainingMs(): Long? = if (required) {
        verified.get()?.let { expireAfter.remainingMs(it.receivedElapsedMs) }
    } else {
        ordinary().expireAfterRemainingMs()
    }

    override fun staleAfterRemainingMs(): Long? = if (required) {
        verified.get()?.let { staleAfter.remainingMs(it.receivedElapsedMs) }
    } else {
        ordinary().staleAfterRemainingMs()
    }

    // Required mode has no cache, so only the ordinary repositories call the listener.
    override fun setCachedFlagsListener(listener: () -> Unit) {
        synchronized(signing.lock) { cachedFlagsListener = listener }
    }

    override fun installFlagsAndContext(
        context: EvaluationContext,
        flags: Map<String, PrecomputedFlag>,
        obfuscation: FlagKeyObfuscation?,
        observeFullEvaluationData: Boolean,
        requestTime: RequestTime?,
        assignmentAuthorized: Boolean
    ): FlagsInstallation = if (required) {
        FlagsInstallation { }
    } else {
        ordinary().installFlagsAndContext(
            context,
            flags,
            obfuscation,
            observeFullEvaluationData,
            requestTime,
            assignmentAuthorized
        )
    }

    override fun installSignedFlagsAndContext(
        context: EvaluationContext,
        flags: Map<String, PrecomputedFlag>,
        obfuscation: FlagKeyObfuscation?,
        proof: VerifiedResponse?,
        observeFullEvaluationData: Boolean,
        requestTime: RequestTime?
    ): FlagsInstallation? {
        // By default, a proof that expired between verification and installation still installs; the client is Stale.
        if (proof != null && signing.permits(context, proof, allowExpired = keepExpired)) {
            val receivedElapsedMs = requestTime?.elapsedRealtimeMs ?: expireAfter.receivedNow()
            @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts a nullable snapshot.
            verified.set(
                VerifiedFlags(
                    context,
                    flags,
                    obfuscation,
                    proof,
                    observeFullEvaluationData,
                    requestTime,
                    receivedElapsedMs
                )
            )
            @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts a nullable context.
            retiredContext.set(null)
        } else if (required) {
            return null
        } else if (proof == null) {
            // Discard any retained verified snapshot so a later failed refresh cannot restore it.
            @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts a nullable snapshot.
            verified.set(null)
        }
        return if (required) {
            FlagsInstallation { onInstalled ->
                onInstalled()
                // A response already past expireAfter is not served, so it does not use the one first-flags notice.
                if (!isExpired()) {
                    firstFlags.complete(if (obfuscation == null) flags.keys else emptySet(), deliverFirstFlags)
                }
            }
        } else {
            ordinary().installFlagsAndContext(context, flags, obfuscation, observeFullEvaluationData, requestTime)
        }
    }

    override fun restoreVerifiedFlags(): FlagsInstallation? = if (required) {
        null
    } else {
        current()?.let {
            ordinary().installFlagsAndContext(
                it.context,
                it.flags,
                it.obfuscation,
                it.observeFullEvaluationData,
                it.requestTime
            )
        }
    }

    @Suppress("ReturnCount") // Stop before resolving a flag when no admissible snapshot exists.
    override fun getEvaluationSnapshot(key: String): FlagEvaluationSnapshot? {
        if (!required) return ordinary().getEvaluationSnapshot(key)
        val state = current() ?: return null
        val encodedKey = state.obfuscation?.encode(key) ?: if (state.obfuscation == null) key else return null
        // Flags past staleAfter are still served; their reason reports the age in place of the server reason.
        return FlagEvaluationSnapshot(
            state.flags[encodedKey]?.let { if (staleAfter.isPast(state.receivedElapsedMs)) it.asStale() else it },
            state.context,
            state.observeFullEvaluationData,
            state.telemetryTargetingKey
        )
    }

    override fun getEvaluationContext(): EvaluationContext? =
        if (required) current()?.context else ordinary().getEvaluationContext()

    override fun getAssignmentsSnapshot(): FlagsAssignmentsSnapshot? = if (required) {
        current()?.takeIf { it.obfuscation == null }?.let { state ->
            val stale = staleAfter.isPast(state.receivedElapsedMs)
            FlagsAssignmentsSnapshot(
                if (stale) {
                    state.flags.mapValues {
                        it.value.asStale()
                    }
                } else {
                    state.flags
                },
                state.context
            )
        }
    } else {
        ordinary().getAssignmentsSnapshot()
    }

    override fun hasConfiguration(): Boolean = if (required) current() != null else ordinary().hasConfiguration()

    override fun hasConfigurationForContext(context: EvaluationContext): Boolean =
        if (required) {
            current()?.let { it.context == context } == true
        } else {
            ordinary().hasConfigurationForContext(context)
        }

    private fun PrecomputedFlag.asStale(): PrecomputedFlag = copy(reason = ResolutionReason.STALE.name)
}
