/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/**
 * Verifies FFE payloads that the Remote Configuration (RC) backend signs.
 *
 * The rules are the ones of libdd-rc `rc_x509_trust::TrustStore::verify`, which uses
 * rustls-webpki. See `features/dd-sdk-android-flags/SIGNED_PAYLOAD.md` for each rule and each difference.
 *
 * The class is thread safe.
 *
 * @param trustedRootsDer the DER of each trusted root certificate.
 * @param endpointHostname the RC endpoint, for example `config.datadoghq.com`. The leaf
 *   must have a DNS SAN equal to it (the DC pin).
 * @param clock gives the verification time in Unix epoch milliseconds.
 * @param usePlatformPkix if true, a chain must also pass the platform `CertPathValidator`.
 * @throws IllegalArgumentException if a root or the hostname is not valid.
 */
internal class SignedPayloadVerifier(
    trustedRootsDer: List<ByteArray>,
    endpointHostname: String,
    private val clock: () -> Long,
    private val usePlatformPkix: Boolean = true
) {
    private val roots: Map<String, ParsedCertificate>
    private val hostname: ByteArray

    /** The untrusted certificates, by SKI. Insertion order is kept for eviction. */
    private val cache = object : LinkedHashMap<String, ParsedCertificate>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ParsedCertificate>?) =
            size > MAX_CACHED_CERTIFICATES
    }

    init {
        require(trustedRootsDer.isNotEmpty()) { "no trusted roots" }
        roots = trustedRootsDer.associate { der ->
            val root = requireNotNull(parseForCache(der)) { "a trusted root is not a valid certificate" }
            root.skiHex to root
        }
        // One trailing dot is allowed, as in libdd-rc. The PRESENTED role rejects a second one.
        val name = endpointHostname.removeSuffix(".").toByteArray(Charsets.US_ASCII)
        require(endpointHostname.all { it.code < 0x80 } && DnsNames.isValid(name, DnsNames.Role.PRESENTED, false)) {
            "endpoint hostname is not a valid DNS name"
        }
        hostname = name
    }

    /**
     * Adds untrusted certificates. A certificate that cannot be parsed, or that has no
     * SKI or AKI of 16 to 64 bytes, is skipped. A later certificate with the same SKI
     * replaces an earlier one.
     */
    fun addCertificates(certificatesDer: List<ByteArray>) {
        val parsed = certificatesDer.mapNotNull { parseForCache(it) }
        synchronized(cache) {
            for (cert in parsed) {
                cache.remove(cert.skiHex)
                cache[cert.skiHex] = cert
            }
        }
    }

    /**
     * Verifies [payload] with a serialized `rc.x509.signature.v1.DetachedSignature`.
     * It never throws for bad input.
     */
    fun verify(payload: ByteArray, detachedSignature: ByteArray): VerifyResult = try {
        verifyOrThrow(payload, detachedSignature)
    } catch (e: RuntimeException) {
        // Not expected. Fail closed if a parser bug throws on hostile input.
        reject(RejectKind.CERT_MALFORMED, "internal error: $e")
    }

    private fun verifyOrThrow(payload: ByteArray, detachedSignature: ByteArray): VerifyResult {
        val nowMillis = clock()
        val (envelope, envelopeError) = DetachedSignature.parse(detachedSignature)
        if (envelope == null) return reject(RejectKind.MALFORMED_ENVELOPE, envelopeError ?: "bad envelope")
        if (envelope.certId.size !in ParsedCertificate.MIN_KEY_ID..ParsedCertificate.MAX_KEY_ID) {
            return reject(RejectKind.MALFORMED_ENVELOPE, "cert_id has ${envelope.certId.size} bytes")
        }

        // Rule 1: find the leaf by SKI.
        val leaf = synchronized(cache) { cache[envelope.certId.toHex()] }
            ?: return reject(RejectKind.MISSING_LEAF_CERT, "no certificate for cert_id ${envelope.certId.toHex()}")

        // Rule 2: build the chain by AKI to SKI. Roots are checked first at each step.
        val intermediates = ArrayList<ParsedCertificate>()
        var next = leaf.akiHex
        val root: ParsedCertificate
        while (true) {
            val r = roots[next]
            if (r != null) {
                root = r
                break
            }
            if (intermediates.size >= MAX_INTERMEDIATES) {
                return reject(RejectKind.CHAIN_BUILD, "more than $MAX_INTERMEDIATES intermediates")
            }
            val issuer = synchronized(cache) { cache[next] }
                ?: return reject(RejectKind.CHAIN_BUILD, "no issuer certificate for AKI $next")
            intermediates.add(issuer)
            next = issuer.akiHex
        }
        val path = listOf(leaf) + intermediates

        // Rules 3 to 5. webpki uses whole seconds, so the PKIX gate does too.
        val nowSeconds = Math.floorDiv(nowMillis, 1000L)
        verifyChain(path, root, nowSeconds)?.let { return it }

        if (usePlatformPkix) {
            PlatformPkix.validate(path.map { it.der }, root.der, nowSeconds * 1000L)?.let {
                return reject(RejectKind.PLATFORM_PKIX, "platform PKIX rejected the chain: $it")
            }
        }

        // Rule 6: the payload signature, ECDSA P-256 with SHA-256, ASN.1 DER.
        if (envelope.signature.size > MAX_SIGNATURE_BYTES) {
            return reject(RejectKind.SIGNATURE, "signature has ${envelope.signature.size} bytes")
        }
        val leafKey = Ecdsa.parsePublicKey(leaf.spki)
        if (leafKey == null || leafKey.curve != Ecdsa.Curve.P256) {
            return reject(RejectKind.SIGNATURE, "leaf key is not ECDSA P-256")
        }
        if (!Ecdsa.verify("SHA256withECDSA", leafKey, payload, envelope.signature)) {
            return reject(RejectKind.SIGNATURE, "payload signature is not valid")
        }
        return VerifyResult.Accepted
    }

    /**
     * The chain checks of webpki `verify_for_usage` and `verify_is_valid_for_subject_name`,
     * in the same order. [path] starts at the leaf. Returns null if the chain is valid.
     */
    private fun verifyChain(path: List<ParsedCertificate>, root: ParsedCertificate, now: Long): VerifyResult.Rejected? {
        for ((i, cert) in path.withIndex()) {
            val what = if (i == 0) "leaf" else "intermediate $i"
            cert.deferredError?.let { (kind, message) -> return reject(kind, "$what: $message") }

            // Validity. webpki: expired if now > notAfter, so notAfter itself is valid.
            if (now <
                cert.notBefore
            ) {
                return reject(RejectKind.CERT_NOT_YET_VALID, "$what is not valid before ${cert.notBefore}")
            }
            if (now > cert.notAfter) return reject(RejectKind.CERT_EXPIRED, "$what expired at ${cert.notAfter}")

            // Basic constraints. The leaf must not be a CA. Each issuer must be a CA.
            if (i == 0 && cert.isCa) return reject(RejectKind.SIGNER_IS_CA, "leaf has CA:TRUE")
            if (i > 0) {
                if (!cert.isCa) return reject(RejectKind.INTERMEDIATE_NOT_CA, "$what does not have CA:TRUE")
                val subCaCount = i - 1
                val pathLen = cert.pathLen
                if (pathLen != null && subCaCount > pathLen) {
                    return reject(RejectKind.PATH_LEN, "$what has pathLenConstraint $pathLen")
                }
            }

            // EKU: codeSigning is required only if the extension is present. This applies
            // to every certificate in the path, as in webpki.
            val eku = cert.eku
            if (eku != null && eku.none { it.contentEquals(EKU_CODE_SIGNING) }) {
                return reject(RejectKind.REQUIRED_EKU, "$what has an EKU extension without codeSigning")
            }

            // Names must chain from the leaf to the root.
            val issuer = if (i + 1 < path.size) path[i + 1] else root
            if (!cert.issuer.encodedEquals(issuer.subject)) {
                return reject(
                    RejectKind.CHAIN_BUILDING_MISMATCH,
                    "$what issuer name is not its AKI issuer subject name"
                )
            }
        }

        // Certificate signatures, from the root down to the leaf.
        var issuerKey =
            Ecdsa.parsePublicKey(root.spki)
                ?: return reject(RejectKind.UNSUPPORTED, "root key is not a supported EC key")
        for (i in path.indices.reversed()) {
            val cert = path[i]
            val algorithm = Ecdsa.certSignatureAlgorithm(cert.signatureAlgorithm)
                ?: return reject(RejectKind.UNSUPPORTED, "certificate $i uses an unsupported signature algorithm")
            if (!Ecdsa.verify(algorithm, issuerKey, cert.tbs.encoded(), cert.signatureValue)) {
                return reject(RejectKind.CERT_SIGNATURE_INVALID, "certificate $i signature is not valid")
            }
            if (i > 0) {
                issuerKey = Ecdsa.parsePublicKey(cert.spki)
                    ?: return reject(RejectKind.UNSUPPORTED, "intermediate $i key is not a supported EC key")
            }
        }

        // Name constraints. The constraints of each CA apply to every certificate below it.
        val budget = intArrayOf(MAX_NAME_CONSTRAINT_COMPARISONS)
        val issuers = listOf(root) + path.drop(1).reversed()
        for ((k, ca) in issuers.withIndex()) {
            val constraints = ca.nameConstraints ?: continue
            val below = path.subList(0, path.size - k)
            for (cert in below) {
                NameConstraintCheck.check(cert, constraints, budget)?.let { (kind, message) ->
                    return reject(kind, message)
                }
            }
        }

        // The DC pin: a DNS SAN of the leaf must equal the endpoint hostname.
        val leaf = path[0]
        val pinned = leaf.subjectAltNames.any {
            it.tag == GeneralName.DNS && DnsNames.equalsIgnoreAsciiCase(it.value, hostname)
        }
        if (!pinned) {
            return reject(
                RejectKind.LEAF_NAME_MISMATCH,
                "leaf has no DNS SAN equal to ${String(hostname, Charsets.US_ASCII)}"
            )
        }

        // RFC 5280 section 4.2.1.3: an issuer with keyUsage must have keyCertSign.
        // libdd-rc does not check this. The platform PKIX validator does.
        for (i in 1 until path.size) {
            val keyUsage = path[i].keyUsage
            if (keyUsage != null && keyUsage and KEY_CERT_SIGN == 0) {
                return reject(RejectKind.ISSUER_KEY_USAGE, "intermediate $i keyUsage does not have keyCertSign")
            }
        }
        return null
    }

    private fun parseForCache(der: ByteArray): ParsedCertificate? =
        if (der.size > MAX_CERTIFICATE_BYTES) null else ParsedCertificate.parse(der)

    private fun reject(kind: RejectKind, message: String) = VerifyResult.Rejected(kind, message)

    private companion object {
        /** libdd-rc `MAX_INTERMEDIATES`. */
        const val MAX_INTERMEDIATES = 6

        /** libdd-rc `Signature::MAX_LENGTH`. */
        const val MAX_SIGNATURE_BYTES = 120

        /** webpki `Budget::name_constraint_comparisons`. */
        const val MAX_NAME_CONSTRAINT_COMPARISONS = 250_000

        const val MAX_CERTIFICATE_BYTES = 16 * 1024
        const val MAX_CACHED_CERTIFICATES = 256

        /** keyUsage bit 5. */
        const val KEY_CERT_SIGN = 1 shl 5

        /** The DER value of OID 1.3.6.1.5.5.7.3.3. */
        val EKU_CODE_SIGNING = byteArrayOf(0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x03)
    }
}
