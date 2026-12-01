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
 * ECDSA with strict input checks. The platform does the math. This code checks the
 * encodings first, so that all API levels and providers see the same accepted inputs.
 */
internal object Ecdsa {

    enum class Curve(val oid: ByteArray, val pointBytes: Int) {
        // 1.2.840.10045.3.1.7
        P256(byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x03, 0x01, 0x07), 65),

        // 1.3.132.0.34
        P384(byteArrayOf(0x2B, 0x81.toByte(), 0x04, 0x00, 0x22), 97),

        // 1.3.132.0.35
        P521(byteArrayOf(0x2B, 0x81.toByte(), 0x04, 0x00, 0x23), 133)
    }

    /** A parsed EC public key. [order] is the curve order n, from the platform. */
    class Key(val curve: Curve, val key: ECPublicKey) {
        val order: BigInteger = key.params.order
    }

    // 1.2.840.10045.2.1, id-ecPublicKey.
    private val EC_PUBLIC_KEY = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x02, 0x01)

    // ecdsa-with-SHA256, SHA384, SHA512 (1.2.840.10045.4.3.2, .3, .4).
    private val ECDSA_WITH = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03)

    /**
     * Parses a SubjectPublicKeyInfo. Only id-ecPublicKey with a named P-256, P-384 or
     * P-521 curve and an uncompressed point is accepted. Returns null for anything else.
     */
    fun parsePublicKey(spki: Tlv): Key? = try {
        val r = spki.reader()
        val alg = r.read(DerReader.SEQUENCE).reader()
        val bits = r.read(DerReader.BIT_STRING)
        r.expectEnd()
        if (!alg.read(DerReader.OID).value().contentEquals(EC_PUBLIC_KEY)) throw DerException("not an EC key")
        val curveOid = alg.read(DerReader.OID).value()
        alg.expectEnd()
        val curve =
            Curve.values().firstOrNull { it.oid.contentEquals(curveOid) } ?: throw DerException("unsupported curve")
        if (bits.length != curve.pointBytes + 1) throw DerException("bad point length")
        if (bits.buf[bits.start].toInt() != 0) throw DerException("point has unused bits")
        if (bits.buf[bits.start + 1].toInt() != 0x04) throw DerException("point is not uncompressed")
        Key(curve, KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki.encoded())) as ECPublicKey)
    } catch (e: DerException) {
        null
    } catch (e: java.security.GeneralSecurityException) {
        null
    } catch (e: ClassCastException) {
        null
    }

    /**
     * Maps a certificate signature AlgorithmIdentifier to a JCA name. Returns null if the
     * algorithm is not ECDSA with SHA-256, SHA-384 or SHA-512 with absent parameters.
     */
    fun certSignatureAlgorithm(algorithm: Tlv): String? = try {
        val r = algorithm.reader()
        val oid = r.read(DerReader.OID).value()
        r.expectEnd()
        if (oid.size != ECDSA_WITH.size + 1 || !oid.copyOf(ECDSA_WITH.size).contentEquals(ECDSA_WITH)) {
            null
        } else {
            when (oid.last().toInt()) {
                2 -> "SHA256withECDSA"
                3 -> "SHA384withECDSA"
                4 -> "SHA512withECDSA"
                else -> null
            }
        }
    } catch (e: DerException) {
        null
    }

    /**
     * True if [signature] is a strict DER `ECDSA-Sig-Value` (RFC 3279 section 2.2.3) for
     * a curve of order [order]: one SEQUENCE of two minimal, positive INTEGERs r and s, with 1 <= r, s < n,
     * and no trailing bytes.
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

    /** Verifies a strict DER ECDSA [signature] over [data]. It never throws. */
    fun verify(algorithm: String, key: Key, data: ByteArray, signature: ByteArray): Boolean {
        if (!isStrictDerSignature(signature, key.order)) return false
        return try {
            val verifier = Signature.getInstance(algorithm)
            verifier.initVerify(key.key)
            verifier.update(data)
            verifier.verify(signature)
        } catch (e: java.security.GeneralSecurityException) {
            false
        } catch (e: RuntimeException) {
            // Some providers throw unchecked exceptions for bad inputs.
            false
        }
    }
}
