/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Request
import okio.Buffer
import okio.ByteString.Companion.decodeBase64
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.NoSuchAlgorithmException
import java.security.ProviderException
import java.security.PublicKey
import java.util.Locale

/**
 * [responseHeaders] holds each name of the signed response list, in list order, with its value or null when absent.
 * [verifiedAt] is the device wall clock at verification, [issuedAt] and [expiresAt] the signed proof window, and
 * [verifiedEffectiveAt] the later of issued-at and the verifier clock at verification, all in unix seconds.
 * [verifiedElapsedMs] is the boot-based elapsed time at verification, in milliseconds. [anchorPin] is the `pin-sha256`
 * form of the anchor that validated the chain, for telemetry only.
 */
internal data class VerifiedResponse(
    val scope: String,
    val verifiedAt: Long,
    val issuedAt: Long,
    val expiresAt: Long,
    val responseHeaders: Map<String, String?>,
    val anchorId: String,
    val anchorPin: String,
    val verifiedEffectiveAt: Long,
    val verifiedElapsedMs: Long
)

/**
 * Native JCA verifies signatures; the pinned anchor never enters a system trust/path builder.
 * The verifier keeps no leaf or intermediate identity between responses, so every valid chain under an anchor passes.
 *
 * @param anchors pinned roots as padded base64 DER; production uses only [ResponseSigningTrustRoots.STAGING_ROOT]
 * @param minimumNotBefore draft revocation floor and issued-at high-water mark per anchor, raised only by fully
 * verified responses
 * @param buildFloor unix seconds below which the verifier never moves its clock; production passes [BUILD_FLOOR], and
 * 0 turns it off for fixtures that run at older times
 * @param leafHost the host that one leaf SAN dNSName must equal (ASCII case-insensitive), from the endpoint table
 * @param origin the endpoint origin that the anchors are for; another request origin has no anchor. Null (tests only)
 * admits any origin
 * @param rust null for the Kotlin verifier ([com.datadog.android.flags.VerifierImplementation.NATIVE]); else the
 * source of the Rust core, which then verifies the path, the chain signatures and the message signature. A null core
 * fails every verification closed
 * @param report receives [REVOKED_CERTIFICATE] and [MINIMUM_NOT_BEFORE_IGNORED]
 */
// Time windows, DER OIDs and integer widths are frozen protocol constants; v1 shares the chain and state functions.
@Suppress("MagicNumber", "TooManyFunctions")
internal class ResponseSigningVerifier(
    anchors: List<String>,
    private val minimumNotBefore: MinimumNotBeforeStore = InMemoryMinimumNotBeforeStore(),
    private val buildFloor: Long = 0L,
    private val leafHost: String = ResponseSigningTrustRoots.STAGING.leafHost,
    private val origin: String? = null,
    private val rust: (() -> RustChainVerifier?)? = null,
    private val report: (String) -> Unit = {}
) {
    private val anchors = anchors.toList()

    // An anchor that is not valid base64 never verifies a chain, so it has no clock.
    private val anchorIds = this.anchors.mapNotNull { root ->
        try {
            base64(root, 4096).signingBytes().sha256().hex()
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private val v1 = ResponseSigningV1(this)

    /**
     * The proof, or the reason that verification failed; exactly one is set. [rule] is the rule code of the failure,
     * for logs and telemetry only.
     */
    class Verification(
        val proof: VerifiedResponse?,
        val failure: ResponseSigningFailureReason?,
        val rule: String? = null
    )

    fun verify(request: Request, status: Int, headers: Headers, body: ByteArray, now: Long): VerifiedResponse? =
        verification(request, status, headers, body, now).proof

    /** [elapsedMs] is the boot-based elapsed time that the proof records for its expiry; see [VerifiedResponse]. */
    fun verification(
        request: Request,
        status: Int,
        headers: Headers,
        body: ByteArray,
        now: Long,
        elapsedMs: Long = 0L
    ): Verification =
        try {
            Verification(verifyProof(request, status, headers, body, now, elapsedMs), null)
        } catch (exception: SigningCheckException) {
            Verification(null, exception.reason, exception.rule)
        } catch (_: NoSuchAlgorithmException) {
            Verification(null, ResponseSigningFailureReason.UNAVAILABLE_CRYPTO)
        } catch (_: ProviderException) {
            Verification(null, ResponseSigningFailureReason.UNAVAILABLE_CRYPTO)
        } catch (_: GeneralSecurityException) {
            Verification(null, ResponseSigningFailureReason.INVALID_CERTIFICATE)
        } catch (_: IllegalArgumentException) {
            Verification(null, ResponseSigningFailureReason.INVALID_PROOF)
        } catch (_: IOException) {
            Verification(null, ResponseSigningFailureReason.INVALID_PROOF)
        }

    private fun verifyProof(
        request: Request,
        status: Int,
        headers: Headers,
        body: ByteArray,
        now: Long,
        elapsedMs: Long
    ): VerifiedResponse {
        signingCheck(anchors.isNotEmpty(), ResponseSigningFailureReason.MISSING_ANCHOR)
        // The second check after the client gate: the anchors are for one endpoint origin only.
        signingCheck(
            origin == null || ResponseSigningTrustRoots.origin(request.url) == origin,
            ResponseSigningFailureReason.MISSING_ANCHOR
        )
        return v1.verify(request, status, headers, body, now, elapsedMs)
    }

    /** The proof window before the anchor is known; the chain checks it again at that anchor's clock. */
    internal fun checkProofWindow(now: Long, issued: Long, expires: Long, rule: String? = null) {
        // Here the clock is only bounded: at least the build floor, at most the highest high-water mark of any anchor.
        val lowestNow = maxOf(now, buildFloor)
        val highestNow = anchorIds.map { effectiveNow(it, now) }.maxOrNull() ?: lowestNow
        signingCheck(
            now >= 0 && expires > issued && expires - issued <= 300 && issued <= highestNow + 30 &&
                expires > lowestNow,
            ResponseSigningFailureReason.EXPIRED_PROOF,
            rule
        )
    }

    /**
     * The chain rules under the pinned anchors (profile rule 8). A root that issued the chain but is outside its
     * validity gives [ResponseSigningFailureReason.EXPIRED_PROOF], as on iOS and the browser.
     */
    internal fun chain(
        leafBytes: ByteArray,
        chainBytes: List<ByteArray>,
        now: Long,
        issued: Long,
        expires: Long,
        signed: SignedMessage? = null
    ) = chainCheck { verifiedChain(leafBytes, chainBytes, now, issued, expires, signed) }

    /** Client state of a response whose signature verified: the leaf floor, then the issued-at high-water mark. */
    internal fun admit(chain: VerifiedChain, issued: Long, now: Long, announcedMinimum: Long?) {
        applyMinimumLeafNotBefore(chain.anchorId, chain.leaf.notBefore, announcedMinimum)
        // The raw device clock caps the mark, so one response moves it at most 30 s past the device clock.
        minimumNotBefore.raiseHighWaterMark(chain.anchorId, minOf(issued, now + 30))
    }

    /**
     * The clock that every time check uses: the device clock, raised to [buildFloor] and to the highest issued-at of a
     * verified response under [anchorId]. A device clock set back cannot make an expired leaf or an old proof valid.
     */
    fun effectiveNow(anchorId: String, now: Long): Long =
        maxOf(maxOf(now, buildFloor), minimumNotBefore.highWaterMark(anchorId) ?: 0L)

    private fun inWindow(at: Long, issued: Long, expires: Long): Boolean = issued <= at + 30 && expires > at

    /** The message and the DER signature that the Rust core verifies with the leaf key. */
    internal class SignedMessage(val message: ByteArray, val signature: ByteArray)

    /**
     * [anchorPin] is the `pin-sha256` form of the anchor, for telemetry. [verifiedAt] is the anchor clock
     * ([effectiveNow]) that the chain was checked at. [signatureValid] is the result of the Rust core for
     * [SignedMessage], or null for the Kotlin verifier.
     */
    internal class VerifiedChain(
        val leaf: Certificate,
        val intermediates: List<Certificate>,
        val anchorId: String,
        val anchorPin: String,
        val verifiedAt: Long,
        val signatureValid: Boolean? = null
    )

    /** Any parse, profile, path or validity failure of the chain is [ResponseSigningFailureReason.INVALID_CERTIFICATE]. */
    private fun chainCheck(block: () -> VerifiedChain): VerifiedChain = try {
        block()
    } catch (exception: SigningCheckException) {
        signingFailure(
            // The size and count codes are proof codes, also in the chain step.
            if (exception.reason == ResponseSigningFailureReason.INVALID_PROOF && exception.rule !in PROOF_RULES) {
                ResponseSigningFailureReason.INVALID_CERTIFICATE
            } else {
                exception.reason
            },
            exception,
            exception.rule
        )
    }

    private fun verifiedChain(
        leafBytes: ByteArray,
        chainBytes: List<ByteArray>,
        now: Long,
        issued: Long,
        expires: Long,
        signed: SignedMessage?
    ): VerifiedChain {
        // With the Rust core, Kotlin checks each link without its signature, and the core verifies the signatures.
        val crypto = rust == null
        val leaf = certificate(leafBytes)
        // Index 0 issued the leaf; each next intermediate issued the previous one.
        val intermediates = chainBytes.map { certificate(it) }
        // Profile order: the leaf (SAN first), then each intermediate (nameConstraints first).
        val names = leaf.subjectAltNames()
        signingCheck(NAME_CONSTRAINTS_OID !in leaf.extensions, rule = NAME_CONSTRAINTS)
        leaf.restrictLeaf()
        leaf.requireKeyIdentifiers(root = false)
        val constraints = intermediates.mapIndexed { index, intermediate ->
            signingCheck(SUBJECT_ALT_NAME !in intermediate.extensions, rule = INTERMEDIATE_SAN)
            intermediate.permittedSubtrees().also {
                intermediate.restrictIntermediate(index)
                intermediate.requireKeyIdentifiers(root = false)
            }
        }
        // The links below the root first: a leaf or intermediate outside its issuer validity is a path failure.
        signingCheck(leaf.issuedBy(intermediates[0], crypto))
        signingCheck(intermediates.zipWithNext().all { (child, parent) -> child.issuedBy(parent, crypto) })
        val issuers = issuers(intermediates[intermediates.size - 1], crypto)
        val anchor = issuers.firstOrNull { issuer ->
            issuer.root.covers(effectiveNow(issuer.id, now), issued, expires) &&
                issuer.root.admitsChain(intermediates.size)
        }
        if (anchor == null) {
            signingCheck(issuers.none { NAME_CONSTRAINTS_OID in it.root.extensions }, rule = NAME_CONSTRAINTS)
            // A root that issued the chain but is outside its validity is a time failure, not a path failure.
            signingCheck(
                issuers.none { it.root.admitsChain(intermediates.size) },
                ResponseSigningFailureReason.EXPIRED_PROOF
            )
        }
        val issuer = anchor ?: signingFailure()
        val anchorId = issuer.id
        // The leaf SKI is unique in the chain, so a lookup by SKI (libdd-rc) finds the leaf.
        val leafKeyId = leaf.subjectKeyId()
        signingCheck((intermediates + issuer.root).none { it.subjectKeyId().contentEquals(leafKeyId) })
        // Each name-constrained intermediate applies; the subtrees of one certificate are a union.
        signingCheck(
            constraints.all { permitted ->
                permitted == null || names.all { name -> permitted.any { within(name, it) } }
            },
            rule = NAME_CONSTRAINTS_PERMITTED
        )
        signingCheck(names.any { it.equals(leafHost, ignoreCase = true) }, rule = LEAF_SITE_HOST)
        // The issuance policy bound; the build floor relies on it to expire every leaked leaf.
        signingCheck(leaf.notAfter - leaf.notBefore <= MAX_LEAF_LIFETIME_SECONDS)
        val at = effectiveNow(anchorId, now)
        // The proof window again, at the anchor clock that the high-water mark raised.
        signingCheck(inWindow(at, issued, expires), ResponseSigningFailureReason.EXPIRED_PROOF, PROOF_TIME_RULE)
        signingCheck(
            leaf.covers(at, issued, expires) && intermediates.all { it.covers(at, issued, expires) },
            ResponseSigningFailureReason.EXPIRED_PROOF
        )
        val signatureValid = rust?.let { source ->
            val core = source() ?: SigningProvider.unavailable()
            rustSignature(core, issuer.bytes, leaf, leafBytes, chainBytes, at, signed)
        }
        return VerifiedChain(leaf, intermediates, anchorId, issuer.pin, at, signatureValid)
    }

    /** [pin] is the `pin-sha256` form of the root, as in [ResponseSigningTrustRoots.anchorPin]. */
    private class Issuer(val id: String, val root: Certificate, val bytes: ByteArray, val pin: String)

    /** The pinned roots that issued [last], the top intermediate. A root needs an SKI; a malformed anchor is skipped. */
    private fun issuers(last: Certificate, crypto: Boolean): List<Issuer> = anchors.mapNotNull { root ->
        val rootBytes = try {
            base64(root, 2 * MAX_CERTIFICATE_BYTES)
        } catch (_: IllegalArgumentException) {
            return@mapNotNull null
        }
        // Outside the catch: SigningCheckException is an IllegalArgumentException, and this is a proof failure.
        signingCheck(rootBytes.size <= MAX_CERTIFICATE_BYTES, rule = ResponseSigningV1.CERTIFICATE_SIZE)
        try {
            val parent = certificate(rootBytes)
            parent.requireKeyIdentifiers(root = true)
            val id = rootBytes.signingBytes().sha256().hex()
            val pin = ResponseSigningTrustRoots.spkiPin(parent.tbs.children[6].encoded)
            if (last.issuedBy(parent, crypto)) Issuer(id, parent, rootBytes, pin) else null
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * The Rust core at the anchor clock [at]: the path from the leaf to [root], the chain signatures and the message
     * signature. Returns false only for a wrong message signature, which the caller reports after the digest check.
     */
    @Suppress("LongParameterList") // The inputs of one core call.
    private fun rustSignature(
        core: RustChainVerifier,
        root: ByteArray,
        leaf: Certificate,
        leafBytes: ByteArray,
        chainBytes: List<ByteArray>,
        at: Long,
        signed: SignedMessage?
    ): Boolean {
        // The core finds the leaf by its SKI; the profile does not require one, so a leaf without it is a Rust gap.
        val keyId = leaf.extensions[SUBJECT_KEY_ID]?.second?.let { identifier(it, false) } ?: ByteArray(0)
        val kind = core.verify(
            root,
            listOf(leafBytes) + chainBytes,
            leafHost,
            at,
            signed?.message ?: ByteArray(0),
            RustChainVerifier.envelope(keyId, signed?.signature ?: NO_SIGNATURE)
        )
        return when (kind) {
            RustChainVerifier.Kind.ACCEPTED -> true
            RustChainVerifier.Kind.SIGNATURE -> false
            else -> RustChainVerifier.failure(kind)
        }
    }

    // Draft leaf-only revocation: runs only after the signature, so only an authentic chain can raise or meet the
    // floor. Intermediates are never compared with the floor; a long-lived intermediate must not cap or revoke.
    private fun applyMinimumLeafNotBefore(anchorId: String, leafNotBefore: Long, announced: Long?) {
        val floor = minimumNotBefore.get(anchorId)
        if (floor != null && leafNotBefore < floor) {
            report(REVOKED_CERTIFICATE)
            signingFailure(ResponseSigningFailureReason.REVOKED_CERTIFICATE)
        }
        if (announced == null) return
        // A response must never revoke its own leaf.
        if (announced > leafNotBefore) {
            report(MINIMUM_NOT_BEFORE_IGNORED)
        } else {
            minimumNotBefore.raise(anchorId, announced)
        }
    }

    internal class Certificate(
        val tbs: SigningDer,
        val signature: ByteArray,
        val publicKey: PublicKey,
        val notBefore: Long,
        val notAfter: Long,
        val extensions: Map<String, Pair<Boolean, ByteArray>>
    ) {
        /** `notBefore <= now < notAfter`; the proof window must also fit inside the certificate validity. */
        fun covers(now: Long, issued: Long, expires: Long): Boolean {
            return notBefore <= now && now < notAfter && issued >= notBefore && expires <= notAfter
        }

        /** [crypto] false checks the linkage only; the Rust core then verifies the signature. */
        @Suppress("ReturnCount") // Reject each issuer linkage before invoking native cryptography.
        fun issuedBy(parent: Certificate, crypto: Boolean = true): Boolean {
            if (!tbs.children[3].encoded.contentEquals(parent.tbs.children[5].encoded) ||
                notBefore < parent.notBefore || notAfter > parent.notAfter
            ) {
                return false
            }
            val aki = authorityKeyId() ?: return false
            if (!aki.contentEquals(parent.subjectKeyId())) return false
            return !crypto || verifySignature(parent.publicKey, tbs.encoded, signature)
        }

        /** The subjectKeyIdentifier, or null without the extension. */
        fun subjectKeyId(): ByteArray? = extensions[SUBJECT_KEY_ID]?.second?.let { identifier(it, false) }

        /** The keyIdentifier of the authorityKeyIdentifier, or null without it. */
        fun authorityKeyId(): ByteArray? = extensions[AUTHORITY_KEY_ID]?.second?.let { identifier(it, true) }

        /** The leaf and each intermediate: an SKI and an AKI keyIdentifier of 16 to 64 bytes. A root: the SKI only. */
        fun requireKeyIdentifiers(root: Boolean) {
            signingCheck(subjectKeyId()?.size in KEY_ID_BYTES)
            if (!root) signingCheck(authorityKeyId()?.size in KEY_ID_BYTES)
        }

        /** The leaf SAN dNSNames, lowercased: at least one, dNSName entries only, each nonempty. */
        fun subjectAltNames(): List<String> {
            val names = extensions[SUBJECT_ALT_NAME]?.second?.let { dnsNames(it) }.orEmpty()
            signingCheck(names.isNotEmpty(), rule = LEAF_SAN)
            return names
        }

        /** The permitted dNSName subtrees of an intermediate, lowercased, or null without nameConstraints. */
        fun permittedSubtrees(): List<String>? = extensions[NAME_CONSTRAINTS_OID]?.let { (critical, value) ->
            signingCheck(critical, rule = NAME_CONSTRAINTS)
            permittedNames(value)
        }

        fun restrictLeaf() {
            val usage = extensions[KEY_USAGE] ?: signingFailure()
            signingCheck(usage.first && usage.second.contentEquals(hex("03020780")))
            // Optional; when present, cA FALSE (the DER default, so omitted) and no path length, critical or not.
            extensions[BASIC_CONSTRAINTS]?.let { signingCheck(it.second.contentEquals(hex("3000"))) }
            // Required, and it must contain codeSigning (webpki `required_if_present`); other purposes may be present.
            val eku = extendedKeyUsages(extensions[EXTENDED_KEY_USAGE]?.second ?: signingFailure())
            signingCheck(CODE_SIGNING_EKU in eku)
        }

        fun restrictIntermediate(index: Int) {
            val basic = extensions[BASIC_CONSTRAINTS] ?: signingFailure()
            val usage = extensions[KEY_USAGE] ?: signingFailure()
            signingCheck(basic.first && usage.first)
            val fields = SigningDer.read(basic.second).sequence()
            signingCheck(fields.size == 2 && fields[0].encoded.contentEquals(hex("0101ff")))
            signingCheck(pathLength(fields[1]) >= index)
            signingCheck(usage.second.contentEquals(hex("03020106")))
            // No EKU, or one with codeSigning (webpki `required_if_present`); FFE or anyExtendedKeyUsage alone rejects.
            signingCheck(
                extensions[EXTENDED_KEY_USAGE]?.second?.let { CODE_SIGNING_EKU in extendedKeyUsages(it) } ?: true
            )
        }

        /** A pinned root may omit EKU and path length; when present, they must admit this chain. */
        fun admitsChain(count: Int): Boolean {
            val length = extensions[BASIC_CONSTRAINTS]?.second
                ?.let { basic -> SigningDer.read(basic).sequence().firstOrNull { it.tag == 2 } }
            return (length == null || pathLength(length) >= count) && rootUsage() &&
                NAME_CONSTRAINTS_OID !in extensions
        }

        private fun rootUsage(): Boolean =
            extensions[EXTENDED_KEY_USAGE]?.second?.let { extendedKeyUsages(it) }
                ?.any { it in ROOT_EXTENDED_KEY_USAGES } ?: true
    }

    // Explicit checks preserve the restricted certificate profile.
    @Suppress("CyclomaticComplexMethod", "StringLiteralDuplication")
    private fun certificate(bytes: ByteArray): Certificate {
        val cert = SigningDer.read(bytes).sequence()
        signingCheck(cert.size == 3)
        val tbs = cert[0].sequence()
        signingCheck(tbs.size == 8 && tbs[0].encoded.contentEquals(hex("a003020102")))
        signingCheck(
            tbs[1].tag == 2 && tbs[1].value.size in 1..20 && tbs[1].value[0].toInt() and 128 == 0 &&
                tbs[1].value.any { it != 0.toByte() }
        )
        validateName(tbs[3])
        validateName(tbs[5])
        val validity = tbs[4].sequence()
        signingCheck(validity.size == 2)
        val notBefore = signingTime(validity[0])
        val notAfter = signingTime(validity[1])
        signingCheck(notBefore < notAfter && notAfter <= MAX_SAFE_INTEGER)
        signingCheck(cert[1].encoded.contentEquals(hex("300a06082a8648ce3d040302")))
        signingCheck(tbs[2].encoded.contentEquals(cert[1].encoded))
        signingCheck(cert[2].tag == 3 && cert[2].value[0] == 0.toByte())
        strictSignature(signingSlice(cert[2].value, 1, cert[2].value.size))
        val spki = tbs[6].sequence()
        signingCheck(spki.size == 2 && spki[0].encoded.contentEquals(hex("301306072a8648ce3d020106082a8648ce3d030107")))
        signingCheck(
            spki[1].tag == 3 && spki[1].value.size == 66 && spki[1].value[0] == 0.toByte() &&
                spki[1].value[1] == 4.toByte()
        )
        signingCheck(tbs[7].tag == 0xa3 && tbs[7].children.size == 1)
        // Every time, in the validity or elsewhere, has the strict form and is not before 1970.
        checkTimes(cert[0])
        val extensions = linkedMapOf<String, Pair<Boolean, ByteArray>>()
        tbs[7].children[0].sequence().forEach { extension ->
            val fields = extension.sequence()
            signingCheck(fields.size in 2..3 && fields[0].tag == 6 && fields[fields.size - 1].tag == 4)
            val oid = fields[0].value.signingBytes().hex()
            signingCheck(!extensions.containsKey(oid))
            val critical = fields.size == 3
            if (critical) signingCheck(fields[1].encoded.contentEquals(hex("0101ff")))
            signingCheck(
                !critical || oid in setOf("551d13", "551d0f", "551d25", "551d0e", "551d23", "551d11", "551d1e")
            )
            signingCheck(oid !in setOf("551d21", "551d24", "551d36"))
            val value = fields[fields.size - 1].value
            checkTimes(SigningDer.read(value))
            if (oid == "551d0e") identifier(value, false)
            if (oid == "551d23") identifier(value, true)
            extensions[oid] = critical to value
        }
        return Certificate(
            cert[0],
            signingSlice(cert[2].value, 1, cert[2].value.size),
            signingPublicKey(tbs[6].encoded),
            notBefore,
            notAfter,
            extensions
        )
    }

    private fun checkTimes(node: SigningDer) {
        if (node.tag == UTC_TIME_TAG || node.tag == GENERALIZED_TIME_TAG) signingCheck(signingTime(node) >= 0)
        node.children.forEach { checkTimes(it) }
    }

    private fun validateName(name: SigningDer) {
        name.sequence().forEach { rdn ->
            signingCheck(rdn.tag == 0x31 && rdn.children.isNotEmpty())
            rdn.children.forEach { attribute ->
                val pair = attribute.sequence()
                signingCheck(pair.size == 2 && pair[0].tag == 6)
            }
        }
    }

    @Suppress("TooManyFunctions") // Protocol encoding and cache identity helpers stay together.
    companion object {
        const val PREFIX = "x-datadog-feature-flags-"

        /**
         * Release build floor (unix seconds, 2026-11-25T00:00:00Z). Each release sets it to its date or shortly before,
         * never later than the release build. A leaf that expired before the release never verifies again.
         */
        const val BUILD_FLOOR = 1795564800L

        /** Longest leaf validity (`notAfter - notBefore`): 72 h plus a 5 min backdate, as the edge and issuance. */
        const val MAX_LEAF_LIFETIME_SECONDS = 259500L
        private const val PROOF_TIME_RULE = ResponseSigningV1.RESPONSE_TIME

        // Domain of the local cache and admission scope only; no signature covers it.
        private const val SCOPE_DOMAIN = "datadog.feature-flags.precomputed-assignments.v1"
        const val MAX_INTERMEDIATES = 3
        const val MAX_CERTIFICATE_BYTES = 4096
        private const val BASIC_CONSTRAINTS = "551d13"
        private const val KEY_USAGE = "551d0f"
        private const val EXTENDED_KEY_USAGE = "551d25"

        // PLACEHOLDER: Datadog must assign the production FFE assignment-signing EKU OID before merge.
        // OID contents (without tag and length) of the placeholder 1.3.6.1.4.1.99999.1.1.
        private const val FFE_ASSIGNMENT_SIGNING_EKU = "2b06010401868d1f0101"

        // OID contents (without tag and length) of anyExtendedKeyUsage 2.5.29.37.0.
        private const val ANY_EXTENDED_KEY_USAGE = "551d2500"

        // OID contents (without tag and length) of id-kp-codeSigning 1.3.6.1.5.5.7.3.3.
        private const val CODE_SIGNING_EKU = "2b06010505070303"

        // A root EKU (webpki does not read a trust anchor EKU); leaves and intermediates need codeSigning.
        private val ROOT_EXTENDED_KEY_USAGES =
            setOf(FFE_ASSIGNMENT_SIGNING_EKU, CODE_SIGNING_EKU, ANY_EXTENDED_KEY_USAGE)
        private const val SUBJECT_ALT_NAME = "551d11"
        private const val NAME_CONSTRAINTS_OID = "551d1e"
        private const val DNS_NAME_TAG = 0x82
        private const val PERMITTED_SUBTREES_TAG = 0xa0
        private const val LEAF_SAN = ResponseSigningV1.LEAF_SAN
        private const val NAME_CONSTRAINTS = ResponseSigningV1.NAME_CONSTRAINTS
        private const val NAME_CONSTRAINTS_PERMITTED = ResponseSigningV1.NAME_CONSTRAINTS_PERMITTED
        private const val LEAF_SITE_HOST = ResponseSigningV1.LEAF_SITE_HOST
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        const val REVOKED_CERTIFICATE = "revoked-certificate"
        const val MINIMUM_NOT_BEFORE_IGNORED = "minimum-not-before-ignored"
        private const val MAX_SAFE_INTEGER = 9007199254740991L
        private const val UTC_TIME_TAG = 23
        private const val GENERALIZED_TIME_TAG = 24
        private const val MAX_PATH_LENGTH = 255L
        private const val MAX_DNS_NAME_BYTES = 253
        private const val MAX_DNS_LABEL_BYTES = 63
        private const val INTERMEDIATE_SAN = ResponseSigningV1.INTERMEDIATE_SAN
        private val PROOF_RULES = setOf(ResponseSigningV1.CERTIFICATE_SIZE, ResponseSigningV1.CHAIN_COUNT)
        private val KEY_ID_BYTES = 16..64

        // A placeholder signature when the response signature does not encode; the caller reports that rule later.
        private val NO_SIGNATURE = byteArrayOf(0)
        private const val AUTHORITY_KEY_ID = "551d23"
        private const val SUBJECT_KEY_ID = "551d0e"
        private val VISIBLE_ASCII: IntRange = 0x21..0x7e
        const val MAX_REQUEST_BYTES = 1024 * 1024
        private const val HTTPS_PORT = 443
        private const val HTTP_PORT = 80
        private const val APPLICATION_ID_HEADER = "dd-application-id"
        private const val CONTENT_TYPE_HEADER = "content-type"
        private const val CAPABILITIES_HEADER = "x-dd-feature-flags-capabilities"
        const val FLAG_SELECTION_IGNORED_HEADER = "dd-flag-selection-ignored"

        // The staging-only x-use-cache is not signed, but it still separates cache scopes.
        private val SCOPE_HEADERS =
            listOf(CONTENT_TYPE_HEADER, APPLICATION_ID_HEADER, CAPABILITIES_HEADER, "x-rkyv", "x-use-cache")

        fun matchesRequest(expected: Request, actual: Request): Boolean =
            ResponseSigningV1.matchesRequest(expected, actual)

        /**
         * Cache and admission scope; omits the RUM application ID, which each signature still covers. A signed request
         * and the unsigned request that it came from share the scope, so it does not depend on the nonce.
         */
        fun scope(request: Request): String {
            ResponseSigningV1.signedRequest(request)
            return scopeTranscript(request).signingBytes().signingBytes().sha256().hex()
        }

        fun unverifiedScope(request: Request): String? = try {
            scopeTranscript(request).signingBytes().signingBytes().sha256().hex()
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun scopeTranscript(request: Request): Buffer {
            val url = request.url
            val body = Buffer()
            try {
                request.body?.writeTo(body)
            } catch (_: IOException) {
                signingFailure()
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
            result.write(withoutDiagnostics(body.signingBytes()).signingBytes().sha256())
            result.write(single(request.headers, "dd-client-token").toByteArray(Charsets.UTF_8).signingBytes().sha256())
            SCOPE_HEADERS.filter { it != APPLICATION_ID_HEADER }.forEach { name ->
                val values = request.headers.values(name)
                signingCheck(values.size <= 1)
                result.writeByte(if (values.isEmpty()) 0 else 1)
                if (values.isNotEmpty()) result.lp(values[0].toByteArray(Charsets.UTF_8))
            }
            val authorization = request.headers.values("authorization")
            signingCheck(authorization.size <= 1)
            result.writeByte(if (authorization.isEmpty()) 0 else 1)
            if (authorization.isNotEmpty()) {
                result.write(authorization[0].toByteArray(Charsets.UTF_8).signingBytes().sha256())
            }
            return result
        }

        /** Lowercase host, IPv6 in brackets, and the port only when it is not the default port of the scheme. */
        fun authority(url: HttpUrl): String {
            val host = if (url.host.contains(':')) "[${url.host}]" else url.host
            val defaultPort = if (url.isHttps) HTTPS_PORT else HTTP_PORT
            return host + if (url.port == defaultPort) "" else ":${url.port}"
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

        private fun Buffer.lp(bytes: ByteArray) {
            writeInt(bytes.size)
            write(bytes)
        }

        // RFC 5280 requires at least one purpose; other purposes stay allowed.
        private fun extendedKeyUsages(bytes: ByteArray): Set<String> {
            val purposes = SigningDer.read(bytes).sequence()
            signingCheck(purposes.isNotEmpty())
            return purposes.map {
                signingCheck(it.tag == 6)
                it.value.signingBytes().hex()
            }.toSet()
        }

        // The leaf SAN: dNSName entries only, each nonempty.
        private fun dnsNames(bytes: ByteArray): List<String> = try {
            SigningDer.read(bytes).sequence().map { name ->
                signingCheck(name.tag == DNS_NAME_TAG && name.value.isNotEmpty(), rule = LEAF_SAN)
                dnsName(name.value, LEAF_SAN)
            }
        } catch (exception: SigningCheckException) {
            signingFailure(rule = exception.rule ?: LEAF_SAN)
        }

        // Permitted dNSName subtrees only: no excluded subtrees, no minimum or maximum, no empty, leading-dot or
        // wildcard name.
        private fun permittedNames(bytes: ByteArray): List<String> = try {
            val fields = SigningDer.read(bytes).sequence()
            signingCheck(fields.size == 1 && fields[0].tag == PERMITTED_SUBTREES_TAG, rule = NAME_CONSTRAINTS)
            val subtrees = fields[0].children
            signingCheck(subtrees.isNotEmpty(), rule = NAME_CONSTRAINTS)
            subtrees.map { subtree ->
                val base = subtree.sequence()
                signingCheck(base.size == 1 && base[0].tag == DNS_NAME_TAG, rule = NAME_CONSTRAINTS)
                dnsName(base[0].value, NAME_CONSTRAINTS)
            }
        } catch (exception: SigningCheckException) {
            signingFailure(rule = exception.rule ?: NAME_CONSTRAINTS)
        }

        // An LDH host name: 1 to 253 bytes, labels of 1 to 63 letters, digits and hyphens, no hyphen at either end of a
        // label. So no wildcard, no underscore, and no empty, leading-dot or trailing-dot label. Lowercased for the
        // ASCII case-insensitive match.
        private fun dnsName(value: ByteArray, rule: String): String {
            val name = value.toString(Charsets.US_ASCII)
            signingCheck(
                value.size in 1..MAX_DNS_NAME_BYTES && !value.any { it.toInt() !in VISIBLE_ASCII } &&
                    name.split('.').all { label ->
                        label.length in 1..MAX_DNS_LABEL_BYTES && !label.startsWith('-') && !label.endsWith('-') &&
                            label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }
                    },
                rule = rule
            )
            return name.lowercase(Locale.US)
        }

        /** [name] equals [subtree] or ends with "." + [subtree]. A `*` is an ordinary character. */
        private fun within(name: String, subtree: String): Boolean = name == subtree || name.endsWith(".$subtree")

        // Decode a non-negative DER INTEGER; values beyond Long saturate because they admit any chain depth.
        // At most 255, as webpki reads it.
        private fun pathLength(node: SigningDer): Long {
            signingCheck(node.tag == 2 && node.value[0].toInt() and 128 == 0 && node.value.size <= 2)
            var value = 0L
            for (byte in node.value) value = (value shl 8) or (byte.toInt() and 255).toLong()
            signingCheck(value <= MAX_PATH_LENGTH)
            return value
        }

        private fun single(headers: Headers, name: String): String {
            val values = headers.values(name)
            signingCheck(values.size == 1)
            return values[0]
        }

        /** Canonical standard base64 of at most [max] decoded bytes. */
        fun base64(value: String, max: Int): ByteArray {
            signingCheck(value.isNotEmpty() && value.length <= ((max + 2) / 3) * 4)
            val decoded = value.decodeBase64() ?: signingFailure()
            signingCheck(decoded.size <= max && decoded.base64() == value)
            return decoded.toByteArray()
        }

        fun seconds(value: String): Long {
            signingCheck(value.matches(Regex("0|[1-9][0-9]{0,15}")))
            return (value.toLongOrNull() ?: signingFailure()).also { signingCheck(it <= MAX_SAFE_INTEGER) }
        }

        /** A DER `ECDSA-Sig-Value` with 1 <= r, s < n. The check does not depend on the provider. */
        private fun strictSignature(bytes: ByteArray) {
            val values = SigningDer.read(bytes).sequence()
            signingCheck(values.size == 2)
            values.forEach {
                signingCheck(it.tag == 2 && it.value.isNotEmpty() && it.value[0].toInt() and 128 == 0)
                val start = if (it.value[0] == 0.toByte()) 1 else 0
                signingCheck(
                    it.value.size - start in 1..32 &&
                        it.value.any { byte -> byte != 0.toByte() }
                )
                signingCheck(belowOrder(signingSlice(it.value, start, it.value.size)))
            }
        }

        private fun identifier(bytes: ByteArray, authority: Boolean): ByteArray? {
            val node = SigningDer.read(bytes)
            if (!authority) {
                signingCheck(node.tag == 4 && node.value.isNotEmpty())
                return node.value
            }
            val fields = node.sequence()
            signingCheck(fields.size == 1)
            return fields.firstOrNull()?.also { signingCheck(it.tag == 0x80 && it.value.isNotEmpty()) }?.value
        }

        private fun hex(value: String): ByteArray = signingHex(value)

        /** True if the minimal unsigned big-endian [value] is below the order n of the P-256 group. */
        private fun belowOrder(value: ByteArray): Boolean =
            value.size < P256_N.size || (value.size == P256_N.size && signingCompare(value, P256_N) < 0)
    }
}
