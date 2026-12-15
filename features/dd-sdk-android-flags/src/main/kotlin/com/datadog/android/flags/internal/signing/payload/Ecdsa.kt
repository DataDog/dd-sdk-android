/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec

/**
 * ECDSA P-256 with SHA-256, the only algorithm that the mobile verifiers accept, from the
 * leaf to the root (the `mobile-p256` profile). libdd-rc allows more algorithms. Here a
 * certificate signature with any other algorithm gives `ChainVerify:Unsupported`.
 *
 * The platform (`java.security`) does the math. This code checks the encodings first, so
 * that all providers see the same accepted inputs.
 */
internal object Ecdsa {

    // The AlgorithmIdentifier contents that webpki compares exactly: id-ecPublicKey with
    // prime256v1, and ecdsa-with-SHA256 (no parameters).
    private val EC_P256 = bytes(6, 7, 42, 134, 72, 206, 61, 2, 1, 6, 8, 42, 134, 72, 206, 61, 3, 1, 7)
    private val ECDSA_SHA256 = bytes(6, 8, 42, 134, 72, 206, 61, 4, 3, 2)

    /** The DER of a P-256 SubjectPublicKeyInfo, up to the uncompressed point. */
    private val P256_SPKI_PREFIX = bytes(
        0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x02, 0x01,
        0x06, 0x08, 0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00
    )

    /** webpki `verify_signed_data`: true if these AlgorithmIdentifier contents are ECDSA P-256 with SHA-256. */
    fun isP256Sha256(signatureAlgorithm: Tlv, keyAlgorithm: Tlv): Boolean =
        signatureAlgorithm.valueEquals(ECDSA_SHA256) && keyAlgorithm.valueEquals(EC_P256)

    /**
     * Verifies an ECDSA P-256 SHA-256 [signature] (ASN.1 DER) over [message]. [point] is the
     * content of the subjectPublicKey BIT STRING, an uncompressed SEC1 point. It never throws.
     */
    fun verifyP256(point: ByteArray, message: ByteArray, signature: ByteArray): Boolean = try {
        if (point.size != 65 || point[0].toInt() != 0x04) {
            false
        } else {
            val key = KeyFactory.getInstance(
                "EC"
            ).generatePublic(X509EncodedKeySpec(P256_SPKI_PREFIX + point)) as ECPublicKey
            if (!isStrictDerSignature(signature, key.params.order)) {
                false
            } else {
                val verifier = Signature.getInstance("SHA256withECDSA")
                verifier.initVerify(key)
                verifier.update(message)
                verifier.verify(signature)
            }
        }
    } catch (e: java.security.GeneralSecurityException) {
        false
    } catch (e: RuntimeException) {
        // Some providers throw unchecked exceptions for bad inputs.
        false
    }

    /**
     * True if [signature] is a strict DER `ECDSA-Sig-Value` (RFC 3279 section 2.2.3) for a
     * curve of order [order]: one SEQUENCE of two minimal, positive INTEGERs r and s, with
     * 1 <= r, s < n, and no trailing bytes. aws-lc has the same rule.
     */
    fun isStrictDerSignature(signature: ByteArray, order: BigInteger): Boolean = try {
        val r = DerReader.single(signature, DerReader.SEQUENCE).reader()
        val rValue = readPositiveInteger(r.read(DerReader.INTEGER))
        val sValue = readPositiveInteger(r.read(DerReader.INTEGER))
        r.expectEnd()
        rValue < order && sValue < order
    } catch (e: DerException) {
        false
    }

    private fun readPositiveInteger(tlv: Tlv): BigInteger {
        val b = tlv.value()
        if (b.isEmpty()) throw DerException("empty INTEGER")
        if (b[0] < 0) throw DerException("negative INTEGER")
        if (b.size > 1 && b[0].toInt() == 0 && b[1] >= 0) throw DerException("non-minimal INTEGER")
        val v = BigInteger(1, b)
        if (v.signum() == 0) throw DerException("zero INTEGER")
        return v
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
}
