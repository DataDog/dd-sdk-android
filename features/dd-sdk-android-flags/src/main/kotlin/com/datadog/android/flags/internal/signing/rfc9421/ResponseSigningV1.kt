/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.rfc9421

import com.datadog.android.internal.utils.toHexString
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.security.Provider
import java.security.PublicKey
import java.security.Security

/**
 * Response signing v1: the FFE profile of RFC 9421 HTTP Message Signatures, from the ffe-system-test-data
 * response-signing `PROFILE.md`. The checks run in the order of the corpus rule codes, so each failure carries the
 * first rule code that the response breaks.
 *
 * This class does not read certificates. The caller runs the chain rules (corpus step 9) between [checkResponse] and
 * [verifySignature], and gives the leaf public key to [verifySignature].
 *
 * The signature base contains the client token and authorization in clear text, so it is never logged.
 *
 * @param providerName the JCA provider of the signature check (see [DEFAULT_SIGNING_PROVIDER]).
 */
@Suppress("TooManyFunctions")
internal class ResponseSigningV1(private val providerName: String = DEFAULT_SIGNING_PROVIDER) {

    // Read once: the provider list does not change for the life of the process.
    private val provider: Provider? by lazy { Security.getProvider(providerName) }

    /** A covered component: [name] is a derived component (`@status`) or a lowercase field name. */
    data class Component(val name: String, val request: Boolean)

    private class SignedRequest(val required: List<Component>, val nonce: String)

    private class Proof(
        val input: SfMember.InnerList,
        val signature: ByteArray,
        val certificate: String,
        val chain: String,
        val digest: String
    )

    private class Parameters(val created: Long, val expires: Long, val keyid: String)

    /**
     * Corpus steps 1 to 8: the request, the proof syntax, the covered components, the parameters, the leaf and chain
     * header encoding, the covered values and the proof window. The caller then runs the chain rules (step 9) on
     * [ParsedProof.leafCertificate] and [ParsedProof.chain], and calls [verifySignature] with the leaf public key.
     *
     * @param request the SDK's own request, with its `Accept-Signature` and `Content-Digest`.
     * @param status the HTTP status of the response.
     * @param headers the response headers, each field line kept apart.
     * @param body the response body bytes.
     * @param nowSeconds the current time, in epoch seconds.
     */
    @Suppress("LongParameterList") // Each value is one input of the profile.
    fun checkResponse(
        request: Request,
        status: Int,
        headers: Headers,
        body: ByteArray,
        nowSeconds: Long
    ): ResponseResult<ParsedProof> = result { parse(request, status, headers, body, nowSeconds) }

    /**
     * Corpus steps 10 and 11, after the chain rules: the response `x-datadog-feature-flags-content-digest`, the
     * signature encoding, then the ECDSA P-256 signature check with [leafPublicKey].
     *
     * @param proof the result of [checkResponse].
     * @param leafPublicKey the public key of [ParsedProof.leafCertificate].
     */
    fun verifySignature(proof: ParsedProof, leafPublicKey: PublicKey): ResponseResult<ParsedProof> = result {
        // Step 10: the response body matches its `x-datadog-feature-flags-content-digest`.
        val digest = digest(proof.digestHeader, RESPONSE_DIGEST_SYNTAX)
        v1Check(digest.contentEquals(proof.bodySha256), RESPONSE_DIGEST)
        checkLeafSignature(leafPublicKey, proof.signatureBase.toByteArray(Charsets.US_ASCII), proof.signature)
        proof
    }

    /**
     * Corpus step 11 alone: the P1363 [signature] encoding, then the ECDSA P-256 check of [message] with
     * [leafPublicKey]. [verifySignature] runs the same check on the signature base.
     *
     * @param leafPublicKey the public key of the leaf certificate.
     * @param message the signed bytes.
     * @param signature the raw P1363 signature (`r || s`).
     */
    fun verifyLeafSignature(leafPublicKey: PublicKey, message: ByteArray, signature: ByteArray): ResponseResult<Unit> =
        result { checkLeafSignature(leafPublicKey, message, signature) }

    @Throws(SigningCheckException::class)
    private fun checkLeafSignature(leafPublicKey: PublicKey, message: ByteArray, signature: ByteArray) {
        v1Check(verifySignature(provider, leafPublicKey, message, der(signature)), SIGNATURE_MISMATCH)
    }

    private fun <T : Any> result(check: () -> T): ResponseResult<T> = try {
        ResponseResult.Accepted(check())
    } catch (exception: SigningCheckException) {
        ResponseResult.Rejected(reason(exception.rule), exception.rule)
    }

    @Throws(SigningCheckException::class)
    private fun parse(request: Request, status: Int, headers: Headers, body: ByteArray, now: Long): ParsedProof {
        v1Check(body.size <= MAX_RESPONSE_BYTES, RESPONSE_TOO_LARGE)
        val sent = signedRequest(request)
        // Step 2: only a 200 response carries a v1 proof.
        v1Check(status == HTTP_OK, RESPONSE_STATUS)
        val proof = proof(headers)
        val covered = covered(proof.input, sent, request)
        val parameters = parameters(proof.input, sent.nonce)
        val leaf = certificateBytes(proof.certificate, CERTIFICATE_BASE64)
        val chain = chain(proof.chain)
        v1Check(parameters.keyid == leaf.sha256().toHexString(), PARAMETER_KEYID_RULE)
        val responseValues = responseValues(covered, request, headers)
        val base = signatureBase(covered, proof.input, request, status, responseValues)
        // Rule 10: a covered leaf floor is canonical unix seconds.
        responseValues[MINIMUM_LEAF_NOT_BEFORE_HEADER]?.let { value ->
            val seconds = value.takeIf { it.matches(UNIX_SECONDS) }?.toLongOrNull()
            v1Check(seconds != null && seconds <= MAX_SAFE_INTEGER, MINIMUM_LEAF_NOT_BEFORE_SYNTAX)
        }
        checkProofWindow(now, parameters.created, parameters.expires)
        return ParsedProof(
            issuedAt = parameters.created,
            expiresAt = parameters.expires,
            coveredHeaders = responseValues.filterKeys { it in ACT_ON_HEADERS },
            leafCertificate = leaf,
            chain = chain,
            signatureBase = base,
            digestHeader = proof.digest,
            signature = proof.signature,
            bodySha256 = body.sha256()
        )
    }

    // Step 3: proof field syntax, presence and uniqueness (rule 7).
    private fun proof(headers: Headers): Proof {
        val inputs = labelMembers(headers.values(SIGNATURE_INPUT_HEADER), SIGNATURE_INPUT_SYNTAX).map { member ->
            val innerList = member as? SfMember.InnerList
            v1Check(innerList?.items?.all { it.value is SfBareItem.Text } == true, SIGNATURE_INPUT_SYNTAX)
            innerList ?: v1Failure(SIGNATURE_INPUT_SYNTAX)
        }
        // Rule 6: the signature member has no parameters.
        val signatures = labelMembers(headers.values(SIGNATURE_HEADER), SIGNATURE_SYNTAX).map { member ->
            v1Check(member.parameters.isEmpty(), SIGNATURE_SYNTAX)
            ((member as? SfMember.Item)?.value as? SfBareItem.Bytes)?.value ?: v1Failure(SIGNATURE_SYNTAX)
        }
        // A proof header with an empty value counts as absent (rule 7).
        val proofLines = PROOF_HEADERS.map { name -> headers.values(name).filter { it.isNotEmpty() } }
        v1Check(
            inputs.isNotEmpty() && signatures.isNotEmpty() && proofLines.all { it.isNotEmpty() },
            MISSING_PROOF
        )
        v1Check(inputs.size == 1 && signatures.size == 1 && proofLines.all { it.size == 1 }, DUPLICATE_PROOF)
        return Proof(inputs[0], signatures[0], proofLines[0][0], proofLines[1][0], proofLines[2][0])
    }

    // Step 4: rules 1, 2 and 3.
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

    // Step 5: rule 6. `keyid` has the hex form here; the caller compares it with the leaf.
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

    // Step 6: the leaf and chain header rules. Only the encoding: the caller reads the certificates.
    private fun chain(value: String): List<ByteArray> {
        // Count the entries before the split; each entry then has the certificateBytes size limit.
        v1Check(value.count { it == ',' } < MAX_INTERMEDIATES, CHAIN_COUNT)
        val entries = value.split(',')
        return entries.map { certificateBytes(it, CHAIN_ENCODING) }
    }

    // An oversized entry is `certificate-size` before any decoding work beyond twice the limit.
    private fun certificateBytes(value: String, rule: String): ByteArray {
        v1Check(value.length <= base64Length(2 * MAX_CERTIFICATE_BYTES), CERTIFICATE_SIZE)
        // The encoded length rounds up to whole 3-byte groups, so a value of that length can decode to 8,193 bytes.
        val bytes = canonicalBase64(value, 2 * MAX_CERTIFICATE_BYTES + 2, rule)
        v1Check(bytes.size <= MAX_CERTIFICATE_BYTES, CERTIFICATE_SIZE)
        return bytes
    }

    // Step 7: rule 5. Each covered response header, with its one value.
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

    private fun signatureBase(
        covered: List<Component>,
        input: SfMember.InnerList,
        request: Request,
        status: Int,
        responseValues: Map<String, String>
    ): String {
        val lines = covered.map { component ->
            val value = when {
                component.name == STATUS -> status.toString().padStart(STATUS_DIGITS, '0')
                component.name.startsWith('@') -> derived(component.name, request)
                component.request -> request.headers.values(component.name).firstOrNull()
                else -> responseValues[component.name]
            } ?: v1Failure(COVERED_COMPONENT_ABSENT)
            StructuredFields.serialize(SfBareItem.Text(component.name)) + (if (component.request) ";$REQ" else "") +
                ": " + value
        }
        return (lines + ("\"@signature-params\": " + StructuredFields.serialize(input))).joinToString("\n")
    }

    // Step 8: rule 9 proof time. The proof lives at most 300 s, and `created` is at most 30 s ahead of now.
    private fun checkProofWindow(now: Long, created: Long, expires: Long) {
        v1Check(
            now >= 0 && expires > created && expires - created <= MAX_PROOF_SECONDS &&
                created <= now + MAX_CLOCK_SKEW_SECONDS && expires > now,
            RESPONSE_TIME
        )
    }

    // Step 11: rule 11. JCA verifies DER on every API level; P1363 is not on all of them.
    private fun der(raw: ByteArray): ByteArray {
        v1Check(raw.size == 2 * SCALAR_BYTES, SIGNATURE_LENGTH)
        val r = half(raw, 0)
        val s = half(raw, SCALAR_BYTES)
        v1Check(inScalarRange(r) && inScalarRange(s), SIGNATURE_ENCODING)
        // Low-s only, so that each proof has one signature encoding.
        v1Check(signingCompare(s, P256_HALF_N) <= 0, SIGNATURE_HIGH_S)
        val integers = derInteger(r) + derInteger(s)
        return byteArrayOf(DER_SEQUENCE, integers.size.toByte()) + integers
    }

    @Suppress("TooManyFunctions") // Request checks and Structured Fields helpers stay together.
    companion object {
        const val LABEL = "feature-flags"
        const val TAG = "datadog.feature-flags.precomputed-assignments.v1"
        const val ALG = "ecdsa-p256-sha256"
        const val ACCEPT_SIGNATURE_HEADER = "accept-signature"
        const val CONTENT_DIGEST_HEADER = "content-digest"
        const val PREFIX = "x-datadog-feature-flags-"
        const val FLAG_SELECTION_IGNORED_HEADER = "dd-flag-selection-ignored"
        const val MINIMUM_LEAF_NOT_BEFORE_HEADER = PREFIX + "minimum-leaf-not-before"
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        const val MAX_REQUEST_BYTES = 1024 * 1024
        const val MAX_INTERMEDIATES = 6
        const val MAX_CERTIFICATE_BYTES = 4096
        private const val MAX_PROOF_SECONDS = 300L
        private const val MAX_CLOCK_SKEW_SECONDS = 30L
        private const val HTTPS_PORT = 443
        private const val HTTP_PORT = 80
        private const val HTTP_OK = 200
        private const val STATUS_DIGITS = 3
        private const val SHA256_BYTES = 32
        private const val SCALAR_BYTES = 32
        private const val DER_SEQUENCE: Byte = 0x30
        private const val DER_SIGN_BIT = 0x80
        private const val SIGNATURE_INPUT_HEADER = "signature-input"
        private const val SIGNATURE_HEADER = "signature"
        private const val SIGNING_CERTIFICATE_HEADER = PREFIX + "signing-certificate"
        private const val SIGNING_CHAIN_HEADER = PREFIX + "signing-chain"
        private const val RESPONSE_DIGEST_HEADER = PREFIX + "content-digest"
        private const val CAPABILITIES_HEADER = "x-dd-feature-flags-capabilities"
        private const val CONTENT_TYPE_HEADER = "content-type"
        private const val CLIENT_TOKEN_HEADER = "dd-client-token"
        private const val STATUS = "@status"
        private const val METHOD = "@method"
        private const val AUTHORITY = "@authority"
        private const val PATH = "@path"
        private const val QUERY = "@query"
        private const val REQ = "req"

        // 1 to 16 decimal digits, with no leading zero except for 0 itself.
        private val UNIX_SECONDS = Regex("0|[1-9][0-9]{0,15}")
        private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

        private val PROOF_HEADERS = listOf(SIGNING_CERTIFICATE_HEADER, SIGNING_CHAIN_HEADER, RESPONSE_DIGEST_HEADER)

        /** Rule 4: the response headers that the SDK acts on, only when the signature covers them. */
        private val ACT_ON_HEADERS = listOf(FLAG_SELECTION_IGNORED_HEADER, MINIMUM_LEAF_NOT_BEFORE_HEADER)

        /** Rule 2: the allowed request headers, in profile order. */
        private val REQUEST_HEADERS = listOf(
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
            FLAG_SELECTION_IGNORED_HEADER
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

        // region Rule codes (ffe-system-test-data response-signing corpus README "Rule codes"), in check order.

        /** Android only: the response body is larger than [MAX_RESPONSE_BYTES]. */
        const val RESPONSE_TOO_LARGE = "response-too-large"
        const val MINIMUM_LEAF_NOT_BEFORE_SYNTAX = "minimum-leaf-not-before-syntax"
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
        const val CHAIN_COUNT = "chain-count"
        const val CHAIN_ENCODING = "chain-encoding"
        const val COVERED_COMPONENT_ABSENT = "covered-component-absent"
        const val MULTIPLE_FIELD_LINES = "multiple-field-lines"
        const val HEADER_VALUE_NOT_ASCII = "header-value-not-ascii"
        const val COMBINED_RESPONSE_HEADER = "combined-response-header"
        const val RESPONSE_TIME = "response-time"
        const val RESPONSE_DIGEST_SYNTAX = "response-digest-syntax"
        const val RESPONSE_DIGEST = "response-digest"
        const val SIGNATURE_LENGTH = "signature-length"
        const val SIGNATURE_ENCODING = "signature-encoding"
        const val SIGNATURE_HIGH_S = "signature-high-s"
        const val SIGNATURE_MISMATCH = "signature-mismatch"

        /** Android only: the JCA provider of the verifier, or its ECDSA, is missing. */
        const val CRYPTO_PROVIDER = "crypto-provider"
        // endregion

        private val REASONS = mapOf(
            RESPONSE_TOO_LARGE to ResponseSigningReason.RESPONSE_TOO_LARGE,
            MISSING_PROOF to ResponseSigningReason.MISSING_PROOF,
            RESPONSE_TIME to ResponseSigningReason.EXPIRED_PROOF,
            RESPONSE_DIGEST to ResponseSigningReason.INVALID_SIGNATURE,
            SIGNATURE_MISMATCH to ResponseSigningReason.INVALID_SIGNATURE,
            CRYPTO_PROVIDER to ResponseSigningReason.UNAVAILABLE_CRYPTO
        ) + listOf(
            ACCEPT_SIGNATURE,
            REQUEST_DIGEST,
            DUPLICATE_REQUEST_HEADER,
            REQUEST_HEADER_NOT_ASCII,
            COMBINED_SEMANTIC_HEADER,
            REQUEST_SHAPE
        ).associateWith { ResponseSigningReason.UNSUPPORTED_REQUEST }

        /** The cross-SDK reason of a rule code; every code that [REASONS] does not name is an invalid proof. */
        fun reason(rule: String): ResponseSigningReason = REASONS[rule] ?: ResponseSigningReason.INVALID_PROOF

        // Step 1: the SDK's own request. A failure means the SDK cannot verify any response to it.
        private fun signedRequest(request: Request): SignedRequest {
            val url = request.url
            v1Check(
                request.method == "POST" && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                    url.fragment == null,
                REQUEST_SHAPE
            )
            val body = requestBody(request)
            v1Check(body.size <= MAX_REQUEST_BYTES, REQUEST_SHAPE)
            val sent = acceptSignature(request.headers)
            val digests = request.headers.values(CONTENT_DIGEST_HEADER)
            v1Check(digests.size == 1, REQUEST_DIGEST)
            v1Check(digest(digests[0], REQUEST_DIGEST).contentEquals(body.sha256()), REQUEST_DIGEST)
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

        private fun acceptSignature(headers: Headers): SignedRequest {
            val lines = headers.values(ACCEPT_SIGNATURE_HEADER)
            v1Check(lines.size == 1, ACCEPT_SIGNATURE)
            // Exactly one member, label `feature-flags`; another label is a reject.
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
        private fun components(innerList: SfMember.InnerList, rule: String): List<Component> =
            innerList.items.map { item ->
                val name = (item.value as? SfBareItem.Text)?.value ?: v1Failure(rule)
                v1Check(item.parameters.all { it == REQ to SfBareItem.Bool(true) }, rule)
                val request = item.parameters.isNotEmpty()
                v1Check(name in (if (request) REQUEST_ALLOWED else RESPONSE_ALLOWED), rule)
                Component(name, request)
            }

        /** Every member `feature-flags` of every field line, in order; a syntax error in any line fails. */
        private fun labelMembers(lines: List<String>, rule: String): List<SfMember> =
            lines.flatMap { line -> StructuredFields.dictionary(line, rule).filter { it.first == LABEL } }
                .map { it.second }

        /** `sha-256=:<32 bytes>:`: a dictionary of exactly one member, with no parameters. */
        private fun digest(value: String, rule: String): ByteArray {
            val members = StructuredFields.dictionary(value, rule)
            v1Check(members.size == 1 && members[0].first == "sha-256", rule)
            val item = members[0].second as? SfMember.Item
            val bytes = (item?.value as? SfBareItem.Bytes)?.value
            v1Check(item?.parameters?.isEmpty() == true && bytes?.size == SHA256_BYTES, rule)
            return bytes ?: v1Failure(rule)
        }

        /**
         * `@method` as sent, `@authority` as v1, and `@path` and `@query` from the parsed request URL (PROFILE.md):
         * [HttpUrl] removes dot segments and percent-encodes as the WHATWG URL parser does. `@query` is `?` plus the
         * query, and `?` alone when the query is empty or absent.
         */
        private fun derived(name: String, request: Request): String = when (name) {
            METHOD -> request.method
            AUTHORITY -> authority(request.url)
            PATH -> request.url.encodedPath
            QUERY -> "?" + (request.url.encodedQuery ?: "")
            else -> v1Failure(COMPONENT_NOT_ALLOWED)
        }

        /** Lowercase host, IPv6 in brackets, and the port only when it is not the default port of the scheme. */
        private fun authority(url: HttpUrl): String {
            val host = if (url.host.contains(':')) "[${url.host}]" else url.host
            val defaultPort = if (url.isHttps) HTTPS_PORT else HTTP_PORT
            return host + if (url.port == defaultPort) "" else ":${url.port}"
        }

        private fun requestBody(request: Request): ByteArray {
            // The request was sent: a one-shot body cannot be written again; a duplex body can still be writing.
            v1Check(request.body?.let { it.isOneShot() || it.isDuplex() } != true, REQUEST_SHAPE)
            val body = Buffer()
            try {
                // The SDK builds its body from bytes, so the length is known: reject -1 or an oversized body unread.
                v1Check(request.body?.contentLength()?.let { it in 0L..MAX_REQUEST_BYTES } != false, REQUEST_SHAPE)
                request.body?.writeTo(body)
            } catch (exception: IOException) {
                v1Failure(REQUEST_SHAPE, exception)
            }
            @Suppress("UnsafeThirdPartyFunctionCall") // An in-memory Buffer reads all its bytes without EOF.
            return body.readByteArray()
        }

        private fun printable(value: String): Boolean = value.all { it.code in PRINTABLE }

        // The two 32-byte halves of a 64-byte raw signature.
        @Suppress("UnsafeThirdPartyFunctionCall") // The caller checks that raw has 64 bytes.
        private fun half(raw: ByteArray, start: Int): ByteArray = raw.copyOfRange(start, start + SCALAR_BYTES)

        /** `1 <= x < n` for a 32-byte big-endian scalar. */
        private fun inScalarRange(value: ByteArray): Boolean =
            signingCompare(value, P256_N) < 0 && value.any { it != 0.toByte() }

        /** Minimal DER INTEGER of an unsigned big-endian value. */
        private fun derInteger(value: ByteArray): ByteArray {
            var start = 0
            while (start < value.size - 1 && value[start] == 0.toByte()) start++
            @Suppress("UnsafeThirdPartyFunctionCall") // start is in 0 until value.size.
            val magnitude = value.copyOfRange(start, value.size)
            val content = if (magnitude[0].toInt() and DER_SIGN_BIT != 0) byteArrayOf(0) + magnitude else magnitude
            return byteArrayOf(2, content.size.toByte()) + content
        }
    }
}
