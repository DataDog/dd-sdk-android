/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import okhttp3.Headers
import okhttp3.Request
import okio.Buffer
import java.io.IOException

internal fun v1Failure(rule: String): Nothing = signingFailure(ResponseSigningV1.reason(rule), rule = rule)

internal fun v1Check(condition: Boolean, rule: String) {
    if (!condition) v1Failure(rule)
}

/**
 * Response signing v1: the FFE profile of RFC 9421 HTTP Message Signatures, from the ffe-system-test-data
 * response-signing `PROFILE.md`. The checks run in the order of the profile rule codes, so each failure carries the
 * first rule code that the response breaks. The chain, time and client state rules are the v1 rules of [verifier].
 *
 * The signature base contains the client token and authorization in clear text, so it is never logged.
 */
@Suppress("MagicNumber") // Rule numbers and wire sizes are frozen protocol constants.
internal class ResponseSigningV1(private val verifier: ResponseSigningVerifier) {

    /** A covered component: [name] is a derived component (`@status`) or a lowercase field name. */
    data class Component(val name: String, val request: Boolean)

    /** What the SDK sent: the required set and nonce of its own `Accept-Signature`. */
    class SignedRequest(val required: List<Component>, val nonce: String)

    private class Proof(
        val input: SfMember.InnerList,
        val signature: ByteArray,
        val certificate: String,
        val chain: String,
        val digest: String
    )

    private class Parameters(val created: Long, val expires: Long, val keyid: String)

    fun verify(
        request: Request,
        status: Int,
        headers: Headers,
        body: ByteArray,
        now: Long,
        elapsedMs: Long
    ): VerifiedResponse {
        signingCheck(
            body.size <= ResponseSigningVerifier.MAX_RESPONSE_BYTES,
            ResponseSigningFailureReason.RESPONSE_TOO_LARGE
        )
        val sent = signedRequest(request)
        v1Check(status == 200, RESPONSE_STATUS)
        val proof = proof(headers)
        val covered = covered(proof.input, sent, request)
        val parameters = parameters(proof.input, sent.nonce)
        val leaf = certificateBytes(proof.certificate, CERTIFICATE_BASE64)
        val chain = chain(proof.chain)
        v1Check(parameters.keyid == leaf.signingBytes().sha256().hex(), PARAMETER_KEYID_RULE)
        val responseValues = responseValues(covered, request, headers)
        val base = signatureBase(covered, proof.input, request, status, responseValues)
        val minimum = responseValues[MINIMUM_LEAF_NOT_BEFORE_HEADER]?.let { minimumLeafNotBefore(it) }
        val created = parameters.created
        verifier.checkProofWindow(now, created, parameters.expires, RESPONSE_TIME)
        val message = base.toByteArray(Charsets.US_ASCII)
        // A signature that does not encode fails after the digest check, as with the Kotlin verifier.
        var encodingFailure: SigningCheckException? = null
        val signature = try {
            der(proof.signature)
        } catch (exception: SigningCheckException) {
            encodingFailure = exception
            null
        }
        val verifiedChain = try {
            val signed = signature?.let { ResponseSigningVerifier.SignedMessage(message, it) }
            verifier.chain(leaf, chain, now, created, parameters.expires, signed)
        } catch (exception: SigningCheckException) {
            val rule = exception.rule
                ?: if (exception.reason == ResponseSigningFailureReason.EXPIRED_PROOF) CERTIFICATE_TIME else CHAIN
            signingFailure(exception.reason, exception, rule)
        }
        val digest = digest(proof.digest, RESPONSE_DIGEST_SYNTAX)
        v1Check(digest.contentEquals(body.signingBytes().sha256().toByteArray()), RESPONSE_DIGEST)
        encodingFailure?.let { signingFailure(it.reason, it, it.rule) }
        val signatureValid = verifiedChain.signatureValid
            ?: verifySignature(verifiedChain.leaf.publicKey, message, signature ?: signingFailure())
        v1Check(signatureValid, SIGNATURE_MISMATCH)
        verifier.admit(verifiedChain, created, now, minimum)
        return VerifiedResponse(
            scope = ResponseSigningVerifier.scope(request),
            verifiedAt = now,
            issuedAt = created,
            expiresAt = parameters.expires,
            responseHeaders = ACT_ON_HEADERS.filter { it in responseValues }.associateWith { responseValues[it] },
            anchorId = verifiedChain.anchorId,
            anchorPin = verifiedChain.anchorPin,
            verifiedEffectiveAt = maxOf(verifiedChain.verifiedAt, created),
            verifiedElapsedMs = elapsedMs
        )
    }

    /** The signature base of a response, after the checks of rule codes 1 to 7; for conformance tests only. */
    fun signatureBase(request: Request, status: Int, headers: Headers): String {
        val sent = signedRequest(request)
        val proof = proof(headers)
        val covered = covered(proof.input, sent, request)
        return signatureBase(covered, proof.input, request, status, responseValues(covered, request, headers))
    }

    // Rule codes 3: proof field syntax, presence and uniqueness (rule 7).
    private fun proof(headers: Headers): Proof {
        val inputs = ffeMembers(headers.values(SIGNATURE_INPUT_HEADER), SIGNATURE_INPUT_SYNTAX).map { member ->
            val inner = member as? SfMember.InnerList
            v1Check(inner?.items?.all { it.value is SfBareItem.Text } == true, SIGNATURE_INPUT_SYNTAX)
            inner ?: v1Failure(SIGNATURE_INPUT_SYNTAX)
        }
        // Rule 6: the signature member has no parameters.
        val signatures = ffeMembers(headers.values(SIGNATURE_HEADER), SIGNATURE_SYNTAX).map { member ->
            v1Check(member.parameters.isEmpty(), SIGNATURE_SYNTAX)
            ((member as? SfMember.Item)?.value as? SfBareItem.Bytes)?.value ?: v1Failure(SIGNATURE_SYNTAX)
        }
        val proofLines = PROOF_HEADERS.map { headers.values(it) }
        v1Check(
            inputs.isNotEmpty() && signatures.isNotEmpty() && proofLines.all { it.isNotEmpty() },
            MISSING_PROOF
        )
        v1Check(inputs.size == 1 && signatures.size == 1 && proofLines.all { it.size == 1 }, DUPLICATE_PROOF)
        return Proof(inputs[0], signatures[0], proofLines[0][0], proofLines[1][0], proofLines[2][0])
    }

    // Rule codes 4: rules 1, 2 and 3.
    private fun covered(input: SfMember.InnerList, sent: SignedRequest, request: Request): List<Component> {
        val covered = components(input, COMPONENT_NOT_ALLOWED)
        v1Check(covered.distinct().size == covered.size, COMPONENT_DUPLICATE)
        v1Check(covered.containsAll(sent.required), REQUIRED_COMPONENT_MISSING)
        v1Check(
            REQUEST_HEADERS.all { request.headers.values(it).isEmpty() || Component(it, true) in covered },
            REQUEST_HEADER_NOT_COVERED
        )
        return covered
    }

    // Rule codes 5: rule 6. `keyid` has the hex form here; the caller compares it with the leaf.
    private fun parameters(input: SfMember.InnerList, nonce: String): Parameters {
        val parameters = input.parameters.toMap()
        v1Check(parameters[PARAMETER_ALG] == SfBareItem.Text(ALG), "parameter-$PARAMETER_ALG")
        v1Check(parameters[PARAMETER_TAG] == SfBareItem.Text(TAG), "parameter-$PARAMETER_TAG")
        v1Check(parameters[PARAMETER_NONCE] == SfBareItem.Text(nonce), "parameter-$PARAMETER_NONCE")
        val keyid = (parameters[PARAMETER_KEYID] as? SfBareItem.Text)?.value?.takeIf { it.matches(KEYID) }
            ?: v1Failure(PARAMETER_KEYID_RULE)
        val (created, expires) = listOf(PARAMETER_CREATED, PARAMETER_EXPIRES).map { key ->
            (parameters[key] as? SfBareItem.Integer)?.value?.takeIf { it >= 0 } ?: v1Failure("parameter-$key")
        }
        v1Check(input.parameters.all { it.first in SIGNATURE_PARAMETERS }, PARAMETER_UNKNOWN)
        return Parameters(created, expires, keyid)
    }

    // Rule codes 6: the v1 leaf and chain header rules.
    private fun chain(value: String): List<ByteArray> {
        val maxEntry = ((ResponseSigningVerifier.MAX_CERTIFICATE_BYTES + 2) / 3) * 4
        v1Check(value.length <= ResponseSigningVerifier.MAX_INTERMEDIATES * (maxEntry + 1), CHAIN_COUNT)
        val entries = value.split(',')
        v1Check(entries.size in 1..ResponseSigningVerifier.MAX_INTERMEDIATES, CHAIN_COUNT)
        return entries.map { certificateBytes(it, CHAIN_ENCODING) }
    }

    // An oversized entry is `certificate-size` before any decoding work beyond twice the limit.
    private fun certificateBytes(value: String, rule: String): ByteArray {
        val max = ResponseSigningVerifier.MAX_CERTIFICATE_BYTES
        v1Check(value.length <= ((2 * max + 2) / 3) * 4, CERTIFICATE_SIZE)
        val bytes = try {
            ResponseSigningVerifier.base64(value, 2 * max)
        } catch (_: SigningCheckException) {
            v1Failure(rule)
        }
        v1Check(bytes.size <= max, CERTIFICATE_SIZE)
        return bytes
    }

    // Rule codes 7: rule 5. Each covered response header, with its one value.
    private fun responseValues(covered: List<Component>, request: Request, headers: Headers): Map<String, String> {
        v1Check(
            covered.filter { !it.name.startsWith('@') }
                .all { (if (it.request) request.headers else headers).values(it.name).isNotEmpty() },
            COVERED_COMPONENT_ABSENT
        )
        val values = covered.filter { !it.name.startsWith('@') && !it.request }
            .associate { it.name to headers.values(it.name) }
        v1Check(values.values.all { it.size == 1 }, MULTIPLE_FIELD_LINES)
        v1Check(values.values.all { printable(it[0]) }, HEADER_VALUE_NOT_ASCII)
        // A stack that joins two field lines gives one value with a comma; only the chain is a list.
        v1Check(
            values.all { (name, found) -> name == SIGNING_CHAIN_HEADER || ',' !in found[0] },
            COMBINED_RESPONSE_HEADER
        )
        return values.mapValues { it.value[0] }
    }

    private fun minimumLeafNotBefore(value: String): Long = try {
        ResponseSigningVerifier.seconds(value)
    } catch (_: SigningCheckException) {
        v1Failure(MINIMUM_LEAF_NOT_BEFORE)
    }

    private fun signatureBase(
        covered: List<Component>,
        input: SfMember.InnerList,
        request: Request,
        status: Int,
        responseValues: Map<String, String>
    ): String {
        val lines = covered.map { component ->
            val value = when {
                component.name == STATUS -> status.toString().padStart(3, '0')
                component.name.startsWith('@') -> derived(component.name, request)
                component.request -> request.headers.values(component.name).firstOrNull()
                else -> responseValues[component.name]
            } ?: v1Failure(COVERED_COMPONENT_ABSENT)
            StructuredFields.serialize(SfBareItem.Text(component.name)) + (if (component.request) ";$REQ" else "") +
                ": " + value
        }
        return (lines + ("\"@signature-params\": " + StructuredFields.serialize(input))).joinToString("\n")
    }

    // Rule codes 11: rule 11. JCA verifies DER on every API level; P1363 is not on all of them.
    private fun der(raw: ByteArray): ByteArray {
        v1Check(raw.size == 64, SIGNATURE_LENGTH)
        val r = signingSlice(raw, 0, 32)
        val s = signingSlice(raw, 32, 64)
        v1Check(inScalarRange(r) && inScalarRange(s), SIGNATURE_ENCODING)
        // Low-s only, so that each proof has one signature encoding.
        v1Check(signingCompare(s, P256_HALF_N) <= 0, SIGNATURE_HIGH_S)
        val integers = derInteger(r) + derInteger(s)
        return byteArrayOf(0x30, integers.size.toByte()) + integers
    }

    @Suppress("TooManyFunctions") // Request preparation, request checks and Structured Fields helpers stay together.
    companion object {
        const val LABEL = "ffe"
        const val TAG = "datadog.feature-flags.precomputed-assignments.v1"
        const val ALG = "ecdsa-p256-sha256"
        const val ACCEPT_SIGNATURE_HEADER = "accept-signature"
        const val CONTENT_DIGEST_HEADER = "content-digest"
        private const val SIGNATURE_INPUT_HEADER = "signature-input"
        private const val SIGNATURE_HEADER = "signature"
        private const val PREFIX = ResponseSigningVerifier.PREFIX
        private const val SIGNING_CERTIFICATE_HEADER = PREFIX + "signing-certificate"
        private const val SIGNING_CHAIN_HEADER = PREFIX + "signing-chain"
        private const val RESPONSE_DIGEST_HEADER = PREFIX + "content-digest"
        private const val MINIMUM_LEAF_NOT_BEFORE_HEADER = PREFIX + "minimum-leaf-not-before"
        private const val CAPABILITIES_HEADER = "x-dd-feature-flags-capabilities"
        private const val CONTENT_TYPE_HEADER = "content-type"
        private const val CLIENT_TOKEN_HEADER = "dd-client-token"
        private const val STATUS = "@status"
        private const val METHOD = "@method"
        private const val AUTHORITY = "@authority"
        private const val PATH = "@path"
        private const val QUERY = "@query"
        private const val REQ = "req"
        private val PROOF_HEADERS = listOf(SIGNING_CERTIFICATE_HEADER, SIGNING_CHAIN_HEADER, RESPONSE_DIGEST_HEADER)

        /** Rule 4: the response headers that the SDK acts on, only when the signature covers them. */
        private val ACT_ON_HEADERS =
            listOf(ResponseSigningVerifier.FLAG_SELECTION_IGNORED_HEADER, MINIMUM_LEAF_NOT_BEFORE_HEADER)

        /** Rule 2: the allowed request headers, in profile order. */
        val REQUEST_HEADERS = listOf(
            CONTENT_DIGEST_HEADER,
            CLIENT_TOKEN_HEADER,
            "authorization",
            CONTENT_TYPE_HEADER,
            "dd-application-id",
            "dd-assignment-token",
            "dd-service",
            "x-rkyv",
            CAPABILITIES_HEADER
        )
        private val REQUEST_ALLOWED = listOf(METHOD, AUTHORITY, PATH, QUERY) + REQUEST_HEADERS
        private val RESPONSE_ALLOWED = listOf(
            STATUS,
            CONTENT_TYPE_HEADER,
            RESPONSE_DIGEST_HEADER,
            SIGNING_CERTIFICATE_HEADER,
            SIGNING_CHAIN_HEADER,
            MINIMUM_LEAF_NOT_BEFORE_HEADER,
            ResponseSigningVerifier.FLAG_SELECTION_IGNORED_HEADER
        )

        /** Rule 1: the fixed required set of the profile "Request" section, in its order. */
        val REQUIRED = listOf(
            Component(STATUS, false),
            Component(CONTENT_TYPE_HEADER, false),
            Component(RESPONSE_DIGEST_HEADER, false),
            Component(SIGNING_CERTIFICATE_HEADER, false),
            Component(SIGNING_CHAIN_HEADER, false),
            Component(METHOD, true),
            Component(AUTHORITY, true),
            Component(PATH, true),
            Component(QUERY, true),
            Component(CONTENT_DIGEST_HEADER, true),
            Component(CLIENT_TOKEN_HEADER, true)
        )

        private const val PARAMETER_CREATED = "created"
        private const val PARAMETER_EXPIRES = "expires"
        private const val PARAMETER_NONCE = "nonce"
        private const val PARAMETER_KEYID = "keyid"
        private const val PARAMETER_ALG = "alg"
        private const val PARAMETER_TAG = "tag"
        private val SIGNATURE_PARAMETERS = setOf(
            PARAMETER_CREATED,
            PARAMETER_EXPIRES,
            PARAMETER_NONCE,
            PARAMETER_KEYID,
            PARAMETER_ALG,
            PARAMETER_TAG
        )
        private val ACCEPT_PARAMETERS = listOf(PARAMETER_ALG, PARAMETER_NONCE, PARAMETER_TAG)
        private val NONCE = Regex("[0-9a-f]{32}")
        private val KEYID = Regex("[0-9a-f]{64}")
        private val PRINTABLE = 0x20..0x7e

        // floor(n / 2), big-endian: the largest low-s value.
        private val P256_HALF_N = signingHex("7fffffff800000007fffffffffffffffde737d56d38bcf4279dce5617e3192a8")

        // region Rule codes (ffe-system-test-data response-signing corpus README "Rule codes"), in check order.
        const val ACCEPT_SIGNATURE = "accept-signature"
        const val REQUEST_DIGEST = "request-digest"
        const val DUPLICATE_REQUEST_HEADER = "duplicate-request-header"
        const val REQUEST_HEADER_NOT_ASCII = "request-header-not-ascii"
        const val COMBINED_SEMANTIC_HEADER = "combined-semantic-header"

        /** Android only: the v1 request shape (POST, HTTPS, no user info or fragment, body of at most 1 MiB). */
        const val REQUEST_SHAPE = "request-shape"
        const val RESPONSE_STATUS = "response-status"
        const val SIGNATURE_INPUT_SYNTAX = "signature-input-syntax"
        const val SIGNATURE_SYNTAX = "signature-syntax"
        const val MISSING_PROOF = "missing-proof"
        const val DUPLICATE_PROOF = "duplicate-proof"
        const val COMPONENT_NOT_ALLOWED = "component-not-allowed"
        const val COMPONENT_DUPLICATE = "component-duplicate"
        const val REQUIRED_COMPONENT_MISSING = "required-component-missing"
        const val REQUEST_HEADER_NOT_COVERED = "request-header-not-covered"
        const val PARAMETER_KEYID_RULE = "parameter-keyid"
        const val PARAMETER_UNKNOWN = "parameter-unknown"
        const val CERTIFICATE_BASE64 = "certificate-base64"
        const val CERTIFICATE_SIZE = "certificate-size"
        const val INTERMEDIATE_SAN = "intermediate-san"
        const val CHAIN_COUNT = "chain-count"
        const val CHAIN_ENCODING = "chain-encoding"
        const val COVERED_COMPONENT_ABSENT = "covered-component-absent"
        const val MULTIPLE_FIELD_LINES = "multiple-field-lines"
        const val HEADER_VALUE_NOT_ASCII = "header-value-not-ascii"
        const val COMBINED_RESPONSE_HEADER = "combined-response-header"

        /** Android only: a covered `minimum-leaf-not-before` that is not canonical unix seconds. */
        const val MINIMUM_LEAF_NOT_BEFORE = "minimum-leaf-not-before"
        const val RESPONSE_TIME = "response-time"

        /** Android only: one code for every v1 chain rule (rule 8); the v1 checks do not name the rule. */
        const val CHAIN = "chain"

        // The RC certificate profile rules that have their own code, in check order.
        const val LEAF_SAN = "leaf-san"
        const val NAME_CONSTRAINTS = "name-constraints"
        const val NAME_CONSTRAINTS_PERMITTED = "name-constraints-permitted"
        const val LEAF_SITE_HOST = "leaf-site-host"
        const val CERTIFICATE_TIME = "certificate-time"
        const val RESPONSE_DIGEST_SYNTAX = "response-digest-syntax"
        const val RESPONSE_DIGEST = "response-digest"
        const val SIGNATURE_LENGTH = "signature-length"
        const val SIGNATURE_ENCODING = "signature-encoding"
        const val SIGNATURE_HIGH_S = "signature-high-s"
        const val SIGNATURE_MISMATCH = "signature-mismatch"

        /** Android only: the pinned crypto provider (see [SigningProvider]) is missing. */
        const val CRYPTO_PROVIDER = "crypto-provider"
        // endregion

        private val REASONS = mapOf(
            MISSING_PROOF to ResponseSigningFailureReason.MISSING_PROOF,
            RESPONSE_TIME to ResponseSigningFailureReason.EXPIRED_PROOF,
            CERTIFICATE_TIME to ResponseSigningFailureReason.EXPIRED_PROOF,
            CHAIN to ResponseSigningFailureReason.INVALID_CERTIFICATE,
            LEAF_SAN to ResponseSigningFailureReason.INVALID_CERTIFICATE,
            NAME_CONSTRAINTS to ResponseSigningFailureReason.INVALID_CERTIFICATE,
            NAME_CONSTRAINTS_PERMITTED to ResponseSigningFailureReason.INVALID_CERTIFICATE,
            LEAF_SITE_HOST to ResponseSigningFailureReason.INVALID_CERTIFICATE,
            INTERMEDIATE_SAN to ResponseSigningFailureReason.INVALID_CERTIFICATE,
            RESPONSE_DIGEST to ResponseSigningFailureReason.INVALID_SIGNATURE,
            SIGNATURE_MISMATCH to ResponseSigningFailureReason.INVALID_SIGNATURE
        ) + listOf(
            ACCEPT_SIGNATURE,
            REQUEST_DIGEST,
            DUPLICATE_REQUEST_HEADER,
            REQUEST_HEADER_NOT_ASCII,
            COMBINED_SEMANTIC_HEADER,
            REQUEST_SHAPE
        ).associateWith { ResponseSigningFailureReason.UNSUPPORTED_REQUEST }

        /** The cross-SDK reason of a rule code; every code that [REASONS] does not name is an invalid proof. */
        fun reason(rule: String): ResponseSigningFailureReason =
            REASONS[rule] ?: ResponseSigningFailureReason.INVALID_PROOF

        /** `Accept-Signature` with the full required set, then `nonce`, `tag` and `alg`, as the profile shows it. */
        fun acceptSignature(nonce: String): String = LABEL + "=" + StructuredFields.serialize(
            SfMember.InnerList(
                REQUIRED.map { component ->
                    SfMember.Item(
                        SfBareItem.Text(component.name),
                        if (component.request) listOf(REQ to SfBareItem.Bool(true)) else emptyList()
                    )
                },
                listOf(
                    PARAMETER_NONCE to SfBareItem.Text(nonce),
                    PARAMETER_TAG to SfBareItem.Text(TAG),
                    PARAMETER_ALG to SfBareItem.Text(ALG)
                )
            )
        )

        /**
         * [original] with `Accept-Signature` and a `Content-Digest` over the exact body bytes that it sends. A non-null
         * [signingHint] is the `x-dd-feature-flags-signing` value ([ResponseSigningTrustRoots.signingHeaderValue]). It
         * is not a covered component.
         */
        fun prepare(original: Request, nonce: String, signingHint: String? = null): Request {
            val digest = requestBody(original).signingBytes().sha256().base64()

            // The caller handles IllegalStateException as an unsupported request.
            @Suppress("UnsafeThirdPartyFunctionCall")
            val builder = original.newBuilder()
                .header("Accept-Signature", acceptSignature(nonce))
                .header("Content-Digest", "sha-256=:$digest:")
            // The caller handles IllegalArgumentException as an unsupported request.
            @Suppress("UnsafeThirdPartyFunctionCall")
            signingHint?.let { builder.header(ResponseSigningTrustRoots.SIGNING_HEADER, it) }
            @Suppress("UnsafeThirdPartyFunctionCall")
            return builder.build()
        }

        /** Rule codes 1: the SDK's own request. A failure means the SDK cannot verify any response to it. */
        fun signedRequest(request: Request): SignedRequest {
            val url = request.url
            v1Check(
                request.method == "POST" && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                    url.fragment == null,
                REQUEST_SHAPE
            )
            val body = requestBody(request)
            v1Check(body.size <= ResponseSigningVerifier.MAX_REQUEST_BYTES, REQUEST_SHAPE)
            val sent = acceptSignature(request.headers)
            val digests = request.headers.values(CONTENT_DIGEST_HEADER)
            v1Check(digests.size == 1, REQUEST_DIGEST)
            v1Check(
                digest(digests[0], REQUEST_DIGEST).contentEquals(body.signingBytes().sha256().toByteArray()),
                REQUEST_DIGEST
            )
            val values = REQUEST_HEADERS.associateWith { request.headers.values(it) }
            v1Check(values.values.all { it.size <= 1 }, DUPLICATE_REQUEST_HEADER)
            v1Check(values.values.all { found -> found.all { printable(it) } }, REQUEST_HEADER_NOT_ASCII)
            // Only the capabilities header is a comma-separated list; a comma elsewhere means combined lines.
            v1Check(
                values.all { (name, found) -> name == CAPABILITIES_HEADER || found.none { ',' in it } },
                COMBINED_SEMANTIC_HEADER
            )
            return sent
        }

        /** The transport sent the same method, URL, body and signed headers as the SDK's own copy. */
        fun matchesRequest(expected: Request, actual: Request): Boolean = try {
            expected.method == actual.method && expected.url == actual.url &&
                requestBody(expected).contentEquals(requestBody(actual)) &&
                (REQUEST_HEADERS + ACCEPT_SIGNATURE_HEADER).all {
                    expected.headers.values(it) == actual.headers.values(it)
                }
        } catch (_: SigningCheckException) {
            false
        }

        private fun acceptSignature(headers: Headers): SignedRequest {
            val lines = headers.values(ACCEPT_SIGNATURE_HEADER)
            v1Check(lines.size == 1, ACCEPT_SIGNATURE)
            // Exactly one member, label `ffe`; another label is a reject.
            val members = StructuredFields.dictionary(lines[0], ACCEPT_SIGNATURE)
            v1Check(members.size == 1 && members[0].first == LABEL, ACCEPT_SIGNATURE)
            val inner = members[0].second as? SfMember.InnerList ?: v1Failure(ACCEPT_SIGNATURE)
            val required = components(inner, ACCEPT_SIGNATURE)
            // Exactly the required set, each component once, and exactly the parameters nonce, tag and alg.
            v1Check(
                required.distinct().size == required.size && required.toSet() == REQUIRED.toSet(),
                ACCEPT_SIGNATURE
            )
            v1Check(inner.parameters.map { it.first }.sorted() == ACCEPT_PARAMETERS, ACCEPT_SIGNATURE)
            val parameters = inner.parameters.toMap()
            val nonce = (parameters[PARAMETER_NONCE] as? SfBareItem.Text)?.value
            v1Check(nonce?.matches(NONCE) == true, ACCEPT_SIGNATURE)
            v1Check(parameters[PARAMETER_TAG] == SfBareItem.Text(TAG), ACCEPT_SIGNATURE)
            v1Check(parameters[PARAMETER_ALG] == SfBareItem.Text(ALG), ACCEPT_SIGNATURE)
            return SignedRequest(required, nonce ?: v1Failure(ACCEPT_SIGNATURE))
        }

        /** Rule 2 for each component: a string, only the bare `;req` parameter, and a name of the allowed set. */
        private fun components(inner: SfMember.InnerList, rule: String): List<Component> = inner.items.map { item ->
            val name = (item.value as? SfBareItem.Text)?.value ?: v1Failure(rule)
            v1Check(item.parameters.all { it == REQ to SfBareItem.Bool(true) }, rule)
            val request = item.parameters.isNotEmpty()
            v1Check(name in (if (request) REQUEST_ALLOWED else RESPONSE_ALLOWED), rule)
            Component(name, request)
        }

        /** Every member `ffe` of every field line, in order; a syntax error in any line fails. */
        private fun ffeMembers(lines: List<String>, rule: String): List<SfMember> =
            lines.flatMap { line -> StructuredFields.dictionary(line, rule).filter { it.first == LABEL } }
                .map { it.second }

        /** `sha-256=:<32 bytes>:`: a dictionary of exactly one member, with no parameters. */
        private fun digest(value: String, rule: String): ByteArray {
            val members = StructuredFields.dictionary(value, rule)
            v1Check(members.size == 1 && members[0].first == "sha-256", rule)
            val item = members[0].second as? SfMember.Item
            val bytes = (item?.value as? SfBareItem.Bytes)?.value
            v1Check(item?.parameters?.isEmpty() == true && bytes?.size == 32, rule)
            return bytes ?: v1Failure(rule)
        }

        /** `@method` as sent, `@authority` as v1, `@path` with its escaping, and `@query` as `?` plus the query. */
        private fun derived(name: String, request: Request): String = when (name) {
            METHOD -> request.method
            AUTHORITY -> ResponseSigningVerifier.authority(request.url)
            PATH -> request.url.encodedPath
            QUERY -> "?" + (request.url.encodedQuery ?: "")
            else -> v1Failure(COMPONENT_NOT_ALLOWED)
        }

        private fun requestBody(request: Request): ByteArray {
            val body = Buffer()
            try {
                request.body?.writeTo(body)
            } catch (_: IOException) {
                v1Failure(REQUEST_SHAPE)
            }
            return body.signingBytes()
        }

        private fun printable(value: String): Boolean = value.all { it.code in PRINTABLE }

        /** `1 <= x < n` for a 32-byte big-endian scalar. */
        private fun inScalarRange(value: ByteArray): Boolean =
            signingCompare(value, P256_N) < 0 && value.any { it != 0.toByte() }

        /** Minimal DER INTEGER of an unsigned big-endian value. */
        private fun derInteger(value: ByteArray): ByteArray {
            var start = 0
            while (start < value.size - 1 && value[start] == 0.toByte()) start++
            val magnitude = signingSlice(value, start, value.size)
            val content = if (magnitude[0].toInt() and 128 != 0) byteArrayOf(0) + magnitude else magnitude
            return byteArrayOf(2, content.size.toByte()) + content
        }
    }
}
