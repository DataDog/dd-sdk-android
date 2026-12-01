/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.model.EvaluationContext
import okhttp3.Headers
import okhttp3.Request
import java.io.IOException
import java.security.ProviderException
import java.security.SecureRandom

/**
 * @param mode the customer opt-in; OFF sends today's requests unchanged
 * @param testTrustedRoots test-only anchors; empty in production, which pins [ResponseSigningTrustRoots.STAGING_ROOT]
 * @param expireVerifiedFlags REQUIRED only: true stops serving verified flags at proof expiry instead of going stale
 * @param buildFloor the verifier clock floor in unix seconds; tests that replay older fixtures set 0
 * @param version the proof format that signed requests ask for
 * @param maxStaleAgeMs REQUIRED only: how long the client serves expired verified flags as Stale, on elapsed time
 */
internal data class ResponseSigningConfiguration(
    val mode: ResponseSigningMode = ResponseSigningMode.OFF,
    val testTrustedRoots: List<String> = emptyList(),
    val expireVerifiedFlags: Boolean = false,
    val buildFloor: Long = ResponseSigningVerifier.BUILD_FLOOR,
    val version: ResponseSigningVersion = ResponseSigningVersion.V2,
    val maxStaleAgeMs: Long = DEFAULT_MAX_STALE_AGE_MS
) {
    /** REQUIRED only: how long expired verified flags stay served as Stale, in seconds; 0 with [expireVerifiedFlags]. */
    val staleLimitSeconds: Long get() = if (expireVerifiedFlags) 0L else maxStaleAgeMs / MILLIS_PER_SECOND

    private companion object {
        const val DEFAULT_MAX_STALE_AGE_MS = 8L * 60 * 60 * 1000
        const val MILLIS_PER_SECOND = 1000L
    }

    val anchors: List<String> get() = testTrustedRoots.ifEmpty { listOf(ResponseSigningTrustRoots.STAGING_ROOT) }
}

/** Prototype: v2 (the RFC 9421 profile) is the default, and v1 stays available so that the two can be compared. */
internal enum class ResponseSigningVersion {
    /** Custom binary transcript, with the `x-datadog-feature-flags-*` request and proof headers. */
    V1,

    /** RFC 9421 HTTP Message Signatures, with `Accept-Signature` and `Content-Digest` on the request. */
    V2
}

/** Serializes request generations with admission; no response can change trust anchors. */
@Suppress("TooManyFunctions") // Each generation, scope and admission check is a separate locked operation.
internal class ResponseSigningState(
    val configuration: ResponseSigningConfiguration,
    private val logger: InternalLogger,
    private val context: ResponseSigningContext = ResponseSigningContext(),
    minimumNotBefore: MinimumNotBeforeStore = InMemoryMinimumNotBeforeStore(),
    private val telemetry: ResponseSigningTelemetry = ResponseSigningTelemetry(logger, "", ""),
    private val elapsedRealtimeMillis: () -> Long,
    private val nowSeconds: () -> Long
) {
    val lock = context.lock
    private var identity = context.snapshot()
    private var generation = 0L
    private var requestedContext: EvaluationContext? = null
    private var expectedScope: String? = null
    val verifier =
        ResponseSigningVerifier(configuration.anchors, minimumNotBefore, configuration.buildFloor) { reason ->
            // Draft revocation details stay in debug output; telemetry carries only the shared event.
            logger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.MAINTAINER,
                { "Flag response signing: $reason" },
                onlyOnce = true
            )
        }

    fun now(): Long = nowSeconds()

    /** Verifies at the current device clock and records the elapsed time that [expiryNow] measures from. */
    fun verification(
        request: Request,
        status: Int,
        headers: Headers,
        body: ByteArray
    ): ResponseSigningVerifier.Verification {
        val elapsedMs = elapsedRealtimeMillis()
        return verifier.verification(request, status, headers, body, now(), elapsedMs)
    }

    /**
     * The clock for the expiry of [proof]: the verifier clock, or the clock at verification plus the elapsed time
     * since then when that is later. A wall-clock step back during the process cannot extend the proof, also when the
     * response arrived late in its window.
     */
    fun expiryNow(proof: VerifiedResponse): Long {
        val elapsedSeconds = (elapsedRealtimeMillis() - proof.verifiedElapsedMs).coerceAtLeast(0) / MILLIS_PER_SECOND
        return maxOf(verifier.effectiveNow(proof.anchorId, now()), proof.verifiedEffectiveAt + elapsedSeconds)
    }

    fun isExpired(proof: VerifiedResponse): Boolean = expiryNow(proof) >= proof.expiresAt

    /** Whether [proof] is past its expiry plus [ResponseSigningConfiguration.staleLimitSeconds]. */
    fun isPastStaleLimit(proof: VerifiedResponse): Boolean =
        expiryNow(proof) >= staleDeadline(proof.expiresAt)

    /** The end of the stale time of a proof that expires at [expiresAt], in unix seconds. */
    fun staleDeadline(expiresAt: Long): Long = expiresAt + configuration.staleLimitSeconds

    fun currentScope(): String? = synchronized(lock) { if (identity === context.snapshot()) expectedScope else null }

    // The previous scope stays readable until prepare() replaces it, as OFF keeps previous assignments during a
    // fetch. Only a new feature identity (stop or restart) clears it.
    fun begin(context: EvaluationContext): Long = synchronized(lock) {
        generation += 1
        requestedContext = context
        val snapshot = this.context.snapshot()
        if (identity !== snapshot) {
            identity = snapshot
            expectedScope = null
        }
        generation
    }

    fun isCurrent(requestGeneration: Long): Boolean = synchronized(lock) {
        requestGeneration == generation && isIdentityCurrent()
    }

    /** Whether [requestGeneration] is still the latest request, whatever the feature lifecycle did. */
    fun isLatest(requestGeneration: Long): Boolean = synchronized(lock) { requestGeneration == generation }

    /** Lifecycle validity only; a newer request generation does not make it false. */
    fun isIdentityCurrent(): Boolean = synchronized(lock) { identity.active && identity === context.snapshot() }

    /** OBSERVE: an accepted response whose request a transport changed persists under that request's own scope. */
    fun rescope(requestGeneration: Long, emitted: Request) {
        val scope = ResponseSigningVerifier.unverifiedScope(emitted)
        admit(requestGeneration) { expectedScope = scope }
    }

    fun admit(requestGeneration: Long, action: () -> Unit): Boolean = synchronized(lock) {
        if (!isCurrent(requestGeneration)) return false
        action()
        true
    }

    /**
     * [allowStale] keeps a proof admissible outside its time window (expired, or the clock moved back); the identity,
     * context and scope still apply. Otherwise the device clock may be at most [CLOCK_STEP_ALLOWANCE_SECONDS] before
     * admission, and [expiryNow] must be before expires-at unless [allowExpired] is true.
     */
    fun permits(
        context: EvaluationContext,
        proof: VerifiedResponse,
        allowStale: Boolean = false,
        allowExpired: Boolean = false
    ): Boolean =
        synchronized(lock) {
            val inWindow = now() + CLOCK_STEP_ALLOWANCE_SECONDS >= proof.verifiedAt &&
                (allowExpired || expiryNow(proof) < proof.expiresAt)
            identity.active && identity === this.context.snapshot() && context == requestedContext &&
                proof.scope == expectedScope && (allowStale || inWindow)
        }

    /** The signed request, or the reason that the SDK could not prepare one; exactly one is set. */
    class Preparation(val request: Request?, val failure: ResponseSigningFailureReason?)

    fun prepare(original: Request, requestGeneration: Long): Preparation = try {
        val nonce = ByteArray(NONCE_BYTES)
        SecureRandom().nextBytes(nonce)
        val request = when (configuration.version) {
            ResponseSigningVersion.V1 -> prepareV1(original, nonce)
            ResponseSigningVersion.V2 -> ResponseSigningV2.prepare(original, nonce.signingBytes().hex())
        }
        val scope = ResponseSigningVerifier.scope(request)
        admit(requestGeneration) { expectedScope = scope }
        Preparation(request, null)
    } catch (exception: SigningCheckException) {
        prepareUnverified(original, requestGeneration, ResponseSigningFailureReason.UNSUPPORTED_REQUEST, exception.rule)
    } catch (_: IllegalArgumentException) {
        prepareUnverified(original, requestGeneration, ResponseSigningFailureReason.UNSUPPORTED_REQUEST)
    } catch (_: IOException) {
        prepareUnverified(original, requestGeneration, ResponseSigningFailureReason.UNSUPPORTED_REQUEST)
    } catch (_: IllegalStateException) {
        prepareUnverified(original, requestGeneration, ResponseSigningFailureReason.UNSUPPORTED_REQUEST)
    } catch (_: ProviderException) {
        prepareUnverified(original, requestGeneration, ResponseSigningFailureReason.UNAVAILABLE_CRYPTO)
    }

    // prepare() handles the IllegalStateException of each build().
    @Suppress("UnsafeThirdPartyFunctionCall")
    private fun prepareV1(original: Request, nonce: ByteArray): Request {
        val capabilities = original.header("x-dd-feature-flags-capabilities")
            ?.split(',')?.map { it.trim() }?.toMutableSet() ?: mutableSetOf()
        capabilities.add(ResponseSigningVerifier.CAPABILITY)
        // The edge buffers responses it signs, so the request keeps its ordinary transport selection.
        val withCapabilities = original.newBuilder()
            .header("x-dd-feature-flags-capabilities", capabilities.sorted().joinToString(","))
            .build()
        // The list names every bound header that the request carries, so the edge binds each name and value.
        val signedHeaders = ResponseSigningVerifier.BOUND_HEADERS
            .filter { withCapabilities.headers.values(it).isNotEmpty() }
            .sorted()
            .joinToString(",")
        return withCapabilities.newBuilder()
            .header(ResponseSigningVerifier.SIGNED_HEADERS_HEADER, signedHeaders)
            .header(ResponseSigningVerifier.PREFIX + "signature-version", ResponseSigningVerifier.SIGNATURE_VERSION)
            .header(ResponseSigningVerifier.PREFIX + "request-nonce", nonce.signingBytes().hex())
            .build()
    }

    private fun prepareUnverified(
        original: Request,
        requestGeneration: Long,
        failure: ResponseSigningFailureReason,
        rule: String? = null
    ): Preparation {
        report(failure, rule)
        if (configuration.mode == ResponseSigningMode.OBSERVE) {
            val scope = ResponseSigningVerifier.unverifiedScope(original)
            admit(requestGeneration) { expectedScope = scope }
        }
        return Preparation(null, failure)
    }

    /**
     * The shared telemetry event for every outcome; a failure also logs the user message (an error when required).
     * [rule] is the v2 rule code of the failure; it goes to telemetry and the maintainer log, never to the user message.
     * [skipped] is the unauthenticated `x-datadog-feature-flags-signing-skipped` value of an unverified response; it is a
     * diagnostic only, for the maintainer log and OBSERVE telemetry, and never changes a decision.
     */
    fun report(failure: ResponseSigningFailureReason?, rule: String? = null, skipped: String? = null) {
        val skippedReason = skipped?.takeIf { failure != null }?.let { sanitizeSkipped(it) }
        telemetry.report(configuration.mode, failure, rule, skippedReason)
        if (failure == null) return
        if (skippedReason != null) {
            logger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.MAINTAINER,
                { "Flag response signing: the edge did not sign ($skippedReason, unauthenticated)" },
                onlyOnce = true
            )
        }
        if (rule != null) {
            logger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.MAINTAINER,
                { "Flag response signing v2 failed: ${failure.code} ($rule)" },
                onlyOnce = true
            )
        }
        logger.log(
            if (configuration.mode == ResponseSigningMode.REQUIRED) {
                InternalLogger.Level.ERROR
            } else {
                InternalLogger.Level.WARN
            },
            InternalLogger.Target.USER,
            { failure.message },
            onlyOnce = true
        )
    }
    companion object {
        const val SIGNING_SKIPPED_HEADER = ResponseSigningVerifier.PREFIX + "signing-skipped"
        private const val NONCE_BYTES = 16
        private const val MAX_SKIPPED_LENGTH = 64
        private val SKIPPED_REASON = Regex("[a-z0-9_-]{1,$MAX_SKIPPED_LENGTH}")

        /** A bounded reason token; any other value is `invalid`, so a response cannot put free text in telemetry. */
        fun sanitizeSkipped(value: String): String = value.trim().takeIf { it.matches(SKIPPED_REASON) } ?: "invalid"
        private const val MILLIS_PER_SECOND = 1000L

        /** A backward clock step up to this size keeps a proof valid; the same as the issued-at allowance. */
        const val CLOCK_STEP_ALLOWANCE_SECONDS = 30L
    }
}
