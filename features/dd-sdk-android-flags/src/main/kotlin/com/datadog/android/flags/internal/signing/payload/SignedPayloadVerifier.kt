/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/**
 * Verifies FFE payloads that the Remote Configuration (RC) backend signs.
 *
 * The rules and their order are the ones of libdd-rc `rc_x509_trust::TrustStore::verify`
 * (commit `15f78ce`, rustls-webpki 0.103.17) and of the `rc-x509-client` envelope checks.
 * See `features/dd-sdk-android-flags/SIGNED_PAYLOAD.md`.
 *
 * The class is thread safe.
 *
 * @param trustedRootsDer the DER of each trusted root certificate.
 * @param endpointHostname the RC endpoint, for example `config.datadoghq.com`, or an IP
 *   address. The leaf must have a DNS SAN (or an iPAddress SAN) that matches it (the DC pin).
 * @param clock gives the verification time in Unix epoch milliseconds.
 * @param usePlatformPkix if true, a chain must also pass the platform `CertPathValidator`.
 *   The default is false: PKIX rejects some chains that libdd-rc accepts.
 * @throws IllegalArgumentException if a root does not load or the hostname is not valid
 *   (libdd-rc `Setup`).
 */
internal class SignedPayloadVerifier(
    trustedRootsDer: List<ByteArray>,
    endpointHostname: String,
    private val clock: () -> Long,
    private val usePlatformPkix: Boolean = false
) {
    private val roots: Map<String, ParsedCertificate>
    private val hostname: ByteArray
    private val hostIp: ByteArray?

    /** The untrusted certificates, by SKI. Insertion order is kept for eviction. */
    private val cache = object : LinkedHashMap<String, ParsedCertificate>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ParsedCertificate>?) =
            size > MAX_CACHED_CERTIFICATES
    }

    init {
        val loaded = LinkedHashMap<String, ParsedCertificate>()
        for (der in trustedRootsDer) {
            val root = requireNotNull(parseForCache(der)) { "a trusted root does not load" }
            loaded[root.skiHex] = root
        }
        roots = loaded
        hostname = endpointHostname.toByteArray(Charsets.UTF_8)
        hostIp = IpAddress.parse(hostname)
        require(hostIp != null || DnsNames.isValid(hostname, DnsNames.Role.REFERENCE, false)) {
            "endpoint hostname is not a DNS name or an IP address"
        }
    }

    /**
     * Adds untrusted certificates. A certificate that does not load in libdd-rc is skipped.
     * A later certificate with the same SKI replaces an earlier one.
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
        VerifyResult.Accepted
    } catch (e: Reject) {
        VerifyResult.Rejected(e.kind, e.message ?: e.kind.name)
    } catch (e: NameConstraintCheck.Violation) {
        VerifyResult.Rejected(e.kind, e.message ?: e.kind.name)
    } catch (e: DerException) {
        // A value that webpki parses at check time is not valid DER.
        VerifyResult.Rejected(RejectKind.CERT_MALFORMED, e.message ?: "malformed certificate")
    } catch (e: RuntimeException) {
        // Not expected. Fail closed if a parser bug throws on hostile input.
        VerifyResult.Rejected(RejectKind.CERT_MALFORMED, "internal error: $e")
    }

    private class Reject(val kind: RejectKind, message: String) : Exception(message)

    private fun fail(kind: RejectKind, message: String): Nothing = throw Reject(kind, message)

    private fun verifyOrThrow(payload: ByteArray, detachedSignature: ByteArray) {
        val nowMillis = clock()

        // The envelope, with the prost rules, then the libdd-rc Signature and CertId length rules.
        val envelope = DetachedSignature.parse(detachedSignature)
            ?: fail(RejectKind.MALFORMED_ENVELOPE, "the DetachedSignature does not decode")
        if (envelope.signature.isEmpty() || envelope.signature.size > MAX_SIGNATURE_BYTES) {
            fail(RejectKind.MALFORMED_ENVELOPE, "the signature has ${envelope.signature.size} bytes")
        }
        if (envelope.certId.size !in ParsedCertificate.MIN_KEY_ID..ParsedCertificate.MAX_KEY_ID) {
            fail(RejectKind.MALFORMED_ENVELOPE, "cert_id has ${envelope.certId.size} bytes")
        }

        // Find the leaf by SKI.
        val leaf = synchronized(cache) { cache[envelope.certId.toHex()] }
            ?: fail(RejectKind.MISSING_LEAF_CERT, "no certificate for cert_id ${envelope.certId.toHex()}")

        // Build the chain by AKI to SKI. Roots are checked first at each step.
        val path = arrayListOf(leaf)
        val root: ParsedCertificate
        while (true) {
            val aki = path.last().akiHex
            val r = roots[aki]
            if (r != null) {
                root = r
                break
            }
            if (path.size >
                MAX_INTERMEDIATES
            ) {
                fail(RejectKind.CHAIN_BUILD, "more than $MAX_INTERMEDIATES intermediates")
            }
            path.add(
                synchronized(cache) {
                    cache[aki]
                } ?: fail(RejectKind.CHAIN_BUILD, "no issuer certificate for AKI $aki")
            )
        }

        val now = Math.floorDiv(nowMillis, 1000L)
        verifyChain(path, root, now)

        if (usePlatformPkix) {
            PlatformPkix.validate(path.map { it.der }, root.der, now * 1000L)?.let {
                fail(RejectKind.PLATFORM_PKIX, "platform PKIX rejected the chain: $it")
            }
        }

        // The payload signature. libdd-rc uses only the leaf key bits, as an ECDSA P-256 key.
        if (!Ecdsa.verifyP256(leaf.key, payload, envelope.signature)) {
            fail(RejectKind.SIGNATURE, "the payload signature is not valid")
        }
    }

    /** webpki `verify_for_usage` and `verify_is_valid_for_subject_name`. [path] starts at the leaf. */
    private fun verifyChain(path: List<ParsedCertificate>, root: ParsedCertificate, now: Long) {
        // webpki `build_chain_inner`: the checks of each certificate, from the leaf up.
        for ((i, cert) in path.withIndex()) {
            val what = if (i == 0) "leaf" else "intermediate $i"
            cert.deferredError?.let { fail(it, "$what does not parse in webpki") }

            // webpki `check_validity`. A time before 1970 is BadDerTime. Expired if now > notAfter.
            val v = cert.validity.reader()
            val nb = v.read()
            val na = v.read()
            val notBefore = ParsedCertificate.time(nb.tag, nb.value())
            val notAfter = ParsedCertificate.time(na.tag, na.value())
            if (notBefore < 0 || notAfter < 0 ||
                notBefore > notAfter
            ) {
                fail(RejectKind.CERT_MALFORMED, "$what has a bad validity")
            }
            if (now < notBefore) fail(RejectKind.CERT_NOT_YET_VALID, "$what is not valid before $notBefore")
            if (now > notAfter) fail(RejectKind.CERT_EXPIRED, "$what expired at $notAfter")

            // Basic constraints. The leaf must not be a CA. Each issuer must be a CA.
            var isCa = false
            var pathLen = -1
            cert.basicConstraints?.let { bc ->
                val r = DerReader.single(bc, DerReader.SEQUENCE).reader()
                r.readOptional(DerReader.BOOLEAN)?.let { isCa = DerReader.boolean(it) }
                if (!r.atEnd()) {
                    // webpki reads pathLenConstraint as a u8.
                    val b = r.read(DerReader.INTEGER).value()
                    pathLen = when {
                        b.size == 1 && b[0] >= 0 -> b[0].toInt()
                        b.size == 2 && b[0].toInt() == 0 && b[1] < 0 -> b[1].toInt() and 0xFF
                        else -> fail(RejectKind.CERT_MALFORMED, "$what pathLenConstraint is not in 0..255")
                    }
                }
                r.expectEnd()
            }
            if (i == 0 && isCa) fail(RejectKind.SIGNER_IS_CA, "leaf has CA:TRUE")
            if (i > 0) {
                if (!isCa) fail(RejectKind.INTERMEDIATE_NOT_CA, "$what does not have CA:TRUE")
                if (pathLen >= 0 && i - 1 > pathLen) fail(RejectKind.PATH_LEN, "$what has pathLenConstraint $pathLen")
            }

            // EKU: codeSigning is required when the extension is present, on every certificate
            // in the path (webpki `KeyUsage::required_if_present`).
            cert.eku?.let { eku ->
                val r = DerReader.single(eku, DerReader.SEQUENCE).reader()
                if (r.atEnd()) fail(RejectKind.CERT_MALFORMED, "$what has an empty EKU extension")
                var found = false
                while (!r.atEnd()) if (r.read(DerReader.OID).valueEquals(EKU_CODE_SIGNING)) found = true
                if (!found) fail(RejectKind.REQUIRED_EKU, "$what has an EKU extension without codeSigning")
            }

            // Names must chain from the leaf to the root.
            val issuer = if (i + 1 < path.size) path[i + 1] else root
            if (!cert.issuer.encodedEquals(issuer.subject)) {
                fail(RejectKind.CHAIN_BUILDING_MISMATCH, "$what issuer name is not the subject name of its AKI issuer")
            }
        }

        // Certificate signatures, from the root down to the leaf.
        var issuerSpki = root.spki
        for (i in path.indices.reversed()) {
            checkSignature(issuerSpki, path[i], i)
            issuerSpki = path[i].spki
        }

        // Name constraints. The constraints of each CA apply to every certificate below it.
        val budget = intArrayOf(MAX_NAME_CONSTRAINT_COMPARISONS)
        for (k in path.indices) {
            // The issuers from the root down: root, path[size - 1], ..., path[1].
            val ca = if (k == 0) root else path[path.size - k]
            val nc = ca.nameConstraints ?: continue
            val (permitted, excluded) = NameConstraintCheck.parse(nc)
            for (cert in path.subList(0, path.size - k)) {
                for (n in NameConstraintCheck.generalNames(cert.subjectAltName)) {
                    NameConstraintCheck.conforms(n.tag, n.value(), permitted, excluded, budget)
                }
                // webpki also checks the subject as a directoryName.
                NameConstraintCheck.conforms(NameConstraintCheck.DIRECTORY, ByteArray(0), permitted, excluded, budget)
            }
        }

        // The DC pin: a SAN of the leaf matches the hostname (webpki `verify_is_valid_for_subject_name`).
        val pinned = NameConstraintCheck.generalNames(path[0].subjectAltName).any { n ->
            if (hostIp != null) {
                n.tag == NameConstraintCheck.IP && n.valueEquals(hostIp)
            } else {
                n.tag == NameConstraintCheck.DNS &&
                    DnsNames.matches(n.value(), hostname, DnsNames.Role.REFERENCE) == true
            }
        }
        if (!pinned) {
            fail(
                RejectKind.LEAF_NAME_MISMATCH,
                "leaf has no SAN that matches ${String(hostname, Charsets.UTF_8)}"
            )
        }
    }

    /** webpki `verify_signed_data`, limited to ECDSA P-256 with SHA-256 (the `mobile-p256` profile). */
    private fun checkSignature(issuerSpki: Tlv, cert: ParsedCertificate, index: Int) {
        val s = DerReader.single(issuerSpki.buf, DerReader.SEQUENCE, issuerSpki.offset, issuerSpki.end).reader()
        val keyAlg = s.read(DerReader.SEQUENCE)
        val bits = s.read(DerReader.BIT_STRING)
        s.expectEnd()
        if (bits.length < 1 ||
            bits.buf[bits.start].toInt() != 0
        ) {
            fail(RejectKind.CERT_MALFORMED, "issuer key has unused bits")
        }
        val key = bits.buf.copyOfRange(bits.start + 1, bits.end)
        // The mobile profile: ECDSA P-256 with SHA-256 only, from the leaf to the root.
        if (!Ecdsa.isP256Sha256(cert.signatureAlgorithm, keyAlg)) {
            fail(RejectKind.UNSUPPORTED, "certificate $index is not signed with ECDSA P-256 and SHA-256")
        }
        if (!Ecdsa.verifyP256(key, cert.tbs.encoded(), cert.signatureValue)) {
            fail(RejectKind.CERT_SIGNATURE_INVALID, "certificate $index signature is not valid")
        }
    }

    private fun parseForCache(der: ByteArray): ParsedCertificate? =
        if (der.size > MAX_CERTIFICATE_BYTES) null else ParsedCertificate.parse(der)

    private companion object {
        /** libdd-rc `MAX_INTERMEDIATES`. */
        const val MAX_INTERMEDIATES = 6

        /** libdd-rc `Signature::MAX_LENGTH`. */
        const val MAX_SIGNATURE_BYTES = 120

        /** webpki `Budget::name_constraint_comparisons`. */
        const val MAX_NAME_CONSTRAINT_COMPARISONS = 250_000

        /**
         * A bound for memory only. libdd-rc loads a large certificate and webpki rejects it
         * later, so the limit is the libdd-rc cache size of the vector checker (1 MiB).
         */
        const val MAX_CERTIFICATE_BYTES = 1 shl 20
        const val MAX_CACHED_CERTIFICATES = 256

        /** The DER value of OID 1.3.6.1.5.5.7.3.3. */
        val EKU_CODE_SIGNING = byteArrayOf(0x2B, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x03)
    }
}
