/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.DatadogSite
import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.internal.getFlagsEndpoint
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsRequestFactory
import com.datadog.android.flags.internal.signing.rfc9421.SigningCheckException
import com.datadog.android.flags.model.EvaluationContext
import okhttp3.Headers
import okhttp3.Request
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.security.ProviderException
import java.security.SecureRandom

/**
 * @param mode the customer opt-in; OFF sends today's requests unchanged
 * @param testTrustedRoots test-only anchors; empty in production, which uses [ResponseSigningTrustRoots]
 * @param expireVerifiedFlags REQUIRED only: true stops serving verified flags at proof expiry instead of going stale
 * @param buildFloor the verifier clock floor in unix seconds; tests that replay older fixtures set 0
 */
internal data class ResponseSigningConfiguration(
    val mode: ResponseSigningMode = ResponseSigningMode.OFF,
    val testTrustedRoots: List<String> = emptyList(),
    val expireVerifiedFlags: Boolean = false,
    val buildFloor: Long = ResponseSigningVerifier.BUILD_FLOOR
) {
    /**
     * The environment of the flags request endpoint ([customFlagEndpoint], else the [site] endpoint), or null: then
     * signing is not available. Test roots replace the roots of the site environment and admit any origin.
     */
    fun environment(site: DatadogSite?, customFlagEndpoint: String?): ResponseSigningEnvironment? {
        val siteEndpoint = site?.getFlagsEndpoint(PrecomputedAssignmentsRequestFactory.COMPUTE_CUSTOMER_DOMAIN)
        if (testTrustedRoots.isEmpty()) return ResponseSigningTrustRoots.environment(customFlagEndpoint ?: siteEndpoint)
        return ResponseSigningTrustRoots.environment(siteEndpoint)?.let { siteEnvironment ->
            val roots = testTrustedRoots.map { PinnedRoot(it, ResponseSigningTrustRoots.anchor(it).orEmpty()) }
            ResponseSigningEnvironment(origin = null, roots = roots, leafHost = siteEnvironment.leafHost)
        }
    }
}

/**
 * The part of the signing setup that comes from the Datadog context. [environment] is null when the flags endpoint of
 * the site has no pinned root. [site] and [sdkVersion] are telemetry properties.
 */
internal class ResponseSigningSite(
    val environment: ResponseSigningEnvironment?,
    val site: String,
    val sdkVersion: String
)

/**
 * Serializes request generations with admission; no response can change trust anchors.
 *
 * [site] reads the Datadog context, which waits for the core context executor. The state calls it once, at the first
 * [prepare] on the network worker, so building a client never waits for that executor. A verified proof exists only
 * after a prepared request, so the reads that check a proof never call it first.
 */
@Suppress("TooManyFunctions") // Each generation, scope and admission check is a separate locked operation.
internal class ResponseSigningState(
    val configuration: ResponseSigningConfiguration,
    site: () -> ResponseSigningSite,
    private val logger: InternalLogger,
    private val context: ResponseSigningContext = ResponseSigningContext(),
    minimumNotBefore: MinimumNotBeforeStore = InMemoryMinimumNotBeforeStore(),
    telemetry: ((ResponseSigningSite) -> ResponseSigningTelemetry)? = null,
    private val elapsedRealtimeMillis: () -> Long,
    private val nowSeconds: () -> Long
) {
    val lock = context.lock
    private var identity = context.snapshot()
    private var generation = 0L
    private var requestedContext: EvaluationContext? = null
    private var expectedScope: String? = null

    private class Trust(
        val environment: ResponseSigningEnvironment?,
        val signingHeader: String?,
        val verifier: ResponseSigningVerifier,
        val telemetry: ResponseSigningTelemetry
    )

    private val trust by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val resolved = site()
        // Without an environment, nothing is verified: the empty environment rejects with missing-anchor.
        val environment = resolved.environment ?: ResponseSigningEnvironment(null, emptyList(), "")
        Trust(
            resolved.environment,
            ResponseSigningTrustRoots.header(environment),
            verifier(environment, minimumNotBefore),
            telemetry?.invoke(resolved) ?: ResponseSigningTelemetry(logger, resolved.site, resolved.sdkVersion)
        )
    }

    /** True when the flags endpoint has a pinned root. The first call reads the site, so call it on a worker thread. */
    fun hasPinnedRoot(): Boolean = trust.environment != null

    /** The [ResponseSigningTrustRoots.HEADER] value of the pinned roots; also the `anchors` telemetry property. */
    val signingHeader: String? get() = trust.signingHeader

    private val verifier: ResponseSigningVerifier get() = trust.verifier

    private fun verifier(environment: ResponseSigningEnvironment, minimumNotBefore: MinimumNotBeforeStore) =
        ResponseSigningVerifier(
            environment,
            minimumNotBefore,
            configuration.buildFloor
        ) { reason ->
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

    fun prepare(original: Request, requestGeneration: Long): Preparation = if (!hasPinnedRoot()) {
        unsupportedSite(original, requestGeneration)
    } else {
        prepareSigned(original, requestGeneration)
    }

    // SecureRandom.nextBytes can throw ProviderException, which the catch below reports as UNAVAILABLE_CRYPTO.
    @Suppress("UnsafeThirdPartyFunctionCall")
    private fun prepareSigned(original: Request, requestGeneration: Long): Preparation = try {
        val nonce = ByteArray(NONCE_BYTES)
        SecureRandom().nextBytes(nonce)
        val request = ResponseSigningRequest.prepare(original, nonce.toByteString().hex(), signingHeader)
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

    // The site has no pinned root. The setup already logged it once, so this sends no telemetry for each fetch.
    private fun unsupportedSite(original: Request, requestGeneration: Long): Preparation {
        if (configuration.mode == ResponseSigningMode.OBSERVE) {
            val scope = ResponseSigningVerifier.unverifiedScope(original)
            admit(requestGeneration) { expectedScope = scope }
        }
        return Preparation(null, ResponseSigningFailureReason.UNSUPPORTED_SITE)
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
     * [rule] is the rule code of the failure; it goes to telemetry and the maintainer log, never to the user message.
     * [skipped] is the unauthenticated `x-datadog-feature-flags-signing-skipped` value of an unverified response; it is a
     * diagnostic only, for the maintainer log and OBSERVE telemetry, and never changes a decision. [anchor] is the
     * [VerifiedResponse.anchorId] of a verified response.
     */
    fun report(
        failure: ResponseSigningFailureReason?,
        rule: String? = null,
        skipped: String? = null,
        anchor: String? = null
    ) {
        val skippedReason = skipped?.takeIf { failure != null }?.let { sanitizeSkipped(it) }
        trust.telemetry.report(configuration.mode, failure, rule, skippedReason, signingHeader, anchor)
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
                { "Flag response signing failed: ${failure.code} ($rule)" },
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
