/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import com.datadog.android.flags.internal.signing.rfc9421.DEFAULT_SIGNING_PROVIDER
import com.datadog.android.flags.internal.signing.rfc9421.ResponseResult
import com.datadog.android.flags.internal.signing.rfc9421.ResponseSigningV1
import com.datadog.android.flags.internal.signing.rfc9421.v1Check
import com.datadog.android.flags.internal.signing.rfc9421.v1Failure
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Request
import okio.Buffer
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.security.Provider
import java.security.Security
import java.util.Locale

/**
 * [responseHeaders] holds each act-on header that the signature covers, with its value. [verifiedAt] is the device
 * wall clock at verification, [issuedAt] and [expiresAt] the signed proof window, and [verifiedEffectiveAt] the later of
 * issued-at and the verifier clock at verification, all in unix seconds. [verifiedElapsedMs] is the boot-based elapsed
 * time at verification, in milliseconds. [anchorId] is the [ChainResult.Verified.anchorId] of the anchor that
 * validated the chain: the key of its client state, and the `anchor` telemetry property.
 */
internal data class VerifiedResponse(
    val scope: String,
    val verifiedAt: Long,
    val issuedAt: Long,
    val expiresAt: Long,
    val responseHeaders: Map<String, String?>,
    val anchorId: String,
    val verifiedEffectiveAt: Long,
    val verifiedElapsedMs: Long
)

/**
 * The client side of response signing v1 around the shared verifiers: [ResponseSigningV1] runs the RFC 9421 rules and
 * [CertificateChainVerifier] the chain rules. This class adds the client state: the verifier clock (the build floor
 * and the issued-at high-water mark of each anchor), the draft leaf revocation floor and the cache scope.
 *
 * @param environment the endpoint origin, pinned roots and leaf host. A null origin (tests only) admits any origin
 * @param minimumNotBefore draft revocation floor and issued-at high-water mark per anchor, raised only by fully
 * verified responses
 * @param buildFloor unix seconds below which the verifier never moves its clock; production passes [BUILD_FLOOR], and
 * 0 turns it off for fixtures that run at older times
 * @param providerName the JCA provider of the signature and chain checks, by name (see [DEFAULT_SIGNING_PROVIDER])
 * @param report receives [REVOKED_CERTIFICATE] and [MINIMUM_NOT_BEFORE_IGNORED]
 */
internal class ResponseSigningVerifier(
    private val environment: ResponseSigningEnvironment,
    private val minimumNotBefore: MinimumNotBeforeStore = InMemoryMinimumNotBeforeStore(),
    private val buildFloor: Long = 0L,
    providerName: String = DEFAULT_SIGNING_PROVIDER,
    private val report: (String) -> Unit = {}
) {
    private val v1 = ResponseSigningV1(providerName)

    // Resolved once, by name; null fails every verification closed with crypto-provider.
    private val provider: Provider? = Security.getProvider(providerName)
    private val chainVerifier = provider?.let { CertificateChainVerifier(it) }

    // The anchor id of each pinned root that decodes, in pin order: the roots of the request header.
    private val anchorIds = ResponseSigningTrustRoots.usableRoots(environment).map { it.anchor }

    /**
     * The proof, or the reason that verification failed; exactly one is set. [rule] is the rule code of the failure,
     * for logs and telemetry only.
     */
    class Verification(
        val proof: VerifiedResponse?,
        val failure: ResponseSigningFailureReason?,
        val rule: String? = null
    )

    /** [elapsedMs] is the boot-based elapsed time that the proof records for its expiry; see [VerifiedResponse]. */
    @Suppress("LongParameterList", "ReturnCount") // One verification; each step can reject.
    fun verification(
        request: Request,
        status: Int,
        headers: Headers,
        body: ByteArray,
        now: Long,
        elapsedMs: Long = 0L
    ): Verification {
        // The second check after the client gate: the anchors are for one endpoint origin only.
        if (anchorIds.isEmpty() ||
            (environment.origin != null && ResponseSigningTrustRoots.origin(request.url) != environment.origin)
        ) {
            return rejected(ResponseSigningFailureReason.MISSING_ANCHOR, SigningRule.MISSING_ANCHOR.code)
        }
        val chainVerifier = chainVerifier
            ?: return rejected(ResponseSigningFailureReason.UNAVAILABLE_CRYPTO, SigningRule.CRYPTO_PROVIDER.code)
        // One clock for every check: the device clock, raised to the build floor and the high-water marks.
        val at = anchorIds.map { effectiveNow(it, now) }.maxOrNull() ?: now
        val proof = when (val result = v1.checkResponse(request, status, headers, body, at)) {
            is ResponseResult.Accepted -> result.value
            is ResponseResult.Rejected -> return rejected(reason(result.reason.code), result.rule)
        }
        val minimum = proof.coveredHeaders[ResponseSigningV1.MINIMUM_LEAF_NOT_BEFORE_HEADER]?.let {
            // ResponseSigningV1 already checked the syntax of a covered value.
            seconds(it) ?: return rejected(ResponseSigningFailureReason.INVALID_PROOF, MINIMUM_LEAF_NOT_BEFORE)
        }
        val chain = chainVerifier.verifyChain(
            proof.leafCertificate,
            proof.chain,
            environment,
            at,
            proof.issuedAt,
            proof.expiresAt
        )
        val verified = when (chain) {
            is ChainResult.Verified -> chain
            is ChainResult.Rejected -> return rejected(reason(chain.reason.code), chain.rule.code)
        }
        when (val signature = v1.verifySignature(proof, verified.leafPublicKey)) {
            is ResponseResult.Accepted -> Unit
            is ResponseResult.Rejected -> return rejected(reason(signature.reason.code), signature.rule)
        }
        // Draft leaf-only revocation: runs only after the signature, so only an authentic chain can raise or meet the
        // floor. Intermediates are never compared with the floor; a long-lived intermediate must not cap or revoke.
        val leafNotBefore = leafNotBefore(proof.leafCertificate)
        if (!admitLeaf(verified.anchorId, leafNotBefore, minimum)) {
            return rejected(ResponseSigningFailureReason.REVOKED_CERTIFICATE, REVOKED_CERTIFICATE)
        }
        // The raw device clock caps the mark, so one response moves it at most 30 s past the device clock.
        minimumNotBefore.raiseHighWaterMark(verified.anchorId, minOf(proof.issuedAt, now + CLOCK_SKEW_SECONDS))
        return Verification(
            VerifiedResponse(
                scope = scope(request),
                verifiedAt = now,
                issuedAt = proof.issuedAt,
                expiresAt = proof.expiresAt,
                responseHeaders = proof.coveredHeaders,
                anchorId = verified.anchorId,
                verifiedEffectiveAt = maxOf(at, proof.issuedAt),
                verifiedElapsedMs = elapsedMs
            ),
            null
        )
    }

    /**
     * The clock that every time check uses: the device clock, raised to [buildFloor] and to the highest issued-at of a
     * verified response under [anchorId]. A device clock set back cannot make an expired leaf or an old proof valid.
     */
    fun effectiveNow(anchorId: String, now: Long): Long =
        maxOf(maxOf(now, buildFloor), minimumNotBefore.highWaterMark(anchorId) ?: 0L)

    /** Applies the stored and the announced minimum leaf not-before; false when the floor revokes the leaf. */
    @Suppress("ReturnCount") // A revoked leaf and a response without an announced minimum return early.
    private fun admitLeaf(anchorId: String, leafNotBefore: Long, announced: Long?): Boolean {
        val floor = minimumNotBefore.get(anchorId)
        if (floor != null && leafNotBefore < floor) {
            report(REVOKED_CERTIFICATE)
            return false
        }
        if (announced == null) return true
        // A response must never revoke its own leaf.
        if (announced > leafNotBefore) {
            report(MINIMUM_NOT_BEFORE_IGNORED)
        } else {
            minimumNotBefore.raise(anchorId, announced)
        }
        return true
    }

    private fun rejected(reason: ResponseSigningFailureReason, rule: String) = Verification(null, reason, rule)

    companion object {
        const val PREFIX = ResponseSigningV1.PREFIX

        /**
         * Release build floor (unix seconds, 2026-11-25T00:00:00Z). Each release sets it to its date or shortly before,
         * never later than the release build. A leaf that expired before the release never verifies again.
         */
        const val BUILD_FLOOR = 1795564800L

        const val REVOKED_CERTIFICATE = "revoked-certificate"
        const val MINIMUM_NOT_BEFORE_IGNORED = "minimum-not-before-ignored"

        /** The value of the covered minimum leaf not-before header is not a unix seconds integer. */
        const val MINIMUM_LEAF_NOT_BEFORE = ResponseSigningV1.MINIMUM_LEAF_NOT_BEFORE_SYNTAX

        private const val CLOCK_SKEW_SECONDS = 30L
        private const val MAX_SAFE_INTEGER = 9007199254740991L
        private val SECONDS = Regex("0|[1-9][0-9]{0,15}")

        // Domain of the local cache and admission scope only; no signature covers it.
        private const val SCOPE_DOMAIN = "datadog.feature-flags.precomputed-assignments.v1"
        private const val HTTPS_PORT = 443
        private const val HTTP_PORT = 80
        private const val APPLICATION_ID_HEADER = "dd-application-id"
        private const val CONTENT_TYPE_HEADER = "content-type"
        private const val CAPABILITIES_HEADER = "x-dd-feature-flags-capabilities"

        // The staging-only x-use-cache is not signed, but it still separates cache scopes.
        private val SCOPE_HEADERS =
            listOf(CONTENT_TYPE_HEADER, APPLICATION_ID_HEADER, CAPABILITIES_HEADER, "x-rkyv", "x-use-cache")

        // The assignment credentials: the request factory sends the assignment token as dd-assignment-token.
        private val CREDENTIAL_HEADERS = listOf("authorization", "dd-assignment-token")

        /** The public reason of a cross-SDK reason [code]; the A and B reasons are a subset. */
        fun reason(code: String): ResponseSigningFailureReason =
            ResponseSigningFailureReason.values().firstOrNull { it.code == code }
                ?: ResponseSigningFailureReason.INVALID_PROOF

        /**
         * Cache and admission scope; omits the RUM application ID, which each signature still covers. A signed request
         * and the unsigned request that it came from share the scope, so it does not depend on the nonce.
         */
        @Suppress("UnsafeThirdPartyFunctionCall") // An in-memory Buffer read cannot fail.
        fun scope(request: Request): String = scopeTranscript(request).readByteString().sha256().hex()

        fun unverifiedScope(request: Request): String? = try {
            scope(request)
        } catch (_: IllegalArgumentException) {
            null
        }

        /** Lowercase host, IPv6 in brackets, and the port only when it is not the default port of the scheme. */
        fun authority(url: HttpUrl): String {
            val host = if (url.host.contains(':')) "[${url.host}]" else url.host
            val defaultPort = if (url.isHttps) HTTPS_PORT else HTTP_PORT
            return host + if (url.port == defaultPort) "" else ":${url.port}"
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // In-memory Buffer writes and in-range copies cannot fail.
        private fun scopeTranscript(request: Request): Buffer {
            val url = request.url
            val body = Buffer()
            try {
                request.body?.writeTo(body)
            } catch (_: IOException) {
                v1Failure(ResponseSigningV1.REQUEST_SHAPE)
            }
            val result = Buffer().writeUtf8(SCOPE_DOMAIN).writeByte(0)
            listOf(
                request.method.uppercase(Locale.US),
                url.scheme,
                authority(url),
                url.encodedPath,
                url.encodedQuery?.let { "?$it" } ?: ""
            )
                .forEach { result.lp(it.toByteArray(Charsets.UTF_8)) }
            result.write(withoutDiagnostics(body.signingBytes()).toByteString().sha256())
            result.write(single(request.headers, "dd-client-token").toByteArray(Charsets.UTF_8).toByteString().sha256())
            SCOPE_HEADERS.filter { it != APPLICATION_ID_HEADER }.forEach { name ->
                val values = request.headers.values(name)
                v1Check(values.size <= 1, ResponseSigningV1.DUPLICATE_REQUEST_HEADER)
                result.writeByte(if (values.isEmpty()) 0 else 1)
                if (values.isNotEmpty()) result.lp(values[0].toByteArray(Charsets.UTF_8))
            }
            // A credential separates scopes by its hash, so a changed or removed credential gets a new scope.
            CREDENTIAL_HEADERS.forEach { name ->
                val values = request.headers.values(name)
                v1Check(values.size <= 1, ResponseSigningV1.DUPLICATE_REQUEST_HEADER)
                result.writeByte(if (values.isEmpty()) 0 else 1)
                if (values.isNotEmpty()) {
                    result.write(values[0].toByteArray(Charsets.UTF_8).toByteString().sha256())
                }
            }
            return result
        }

        // Diagnostics identify a fetch, not an assignment scope. Signature verification still hashes every wire byte.
        private fun withoutDiagnostics(body: ByteArray): ByteArray = try {
            val json = JsonParser.parseString(body.toString(Charsets.UTF_8))
            if (json.isJsonObject && json.asJsonObject.has("diagnostics")) {
                json.asJsonObject.remove("diagnostics")
                json.toString().toByteArray(Charsets.UTF_8)
            } else {
                body
            }
        } catch (_: JsonParseException) {
            body
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // In-memory Buffer writes cannot fail.
        private fun Buffer.lp(bytes: ByteArray) {
            writeInt(bytes.size)
            write(bytes)
        }

        private fun single(headers: Headers, name: String): String {
            val values = headers.values(name)
            v1Check(values.size == 1, ResponseSigningV1.DUPLICATE_REQUEST_HEADER)
            return values[0]
        }

        /** A canonical unix seconds integer, or null. */
        private fun seconds(value: String): Long? =
            value.takeIf { it.matches(SECONDS) }?.toLongOrNull()?.takeIf { it <= MAX_SAFE_INTEGER }

        // The chain verifier accepted the leaf, so it parses; a leaf that does not is treated as the oldest one.
        private fun leafNotBefore(leaf: ByteArray): Long =
            (SigningCertificateParser.tryParse(leaf) as? CertificateParse.Parsed)?.certificate?.notBefore
                ?: Long.MIN_VALUE
    }
}
