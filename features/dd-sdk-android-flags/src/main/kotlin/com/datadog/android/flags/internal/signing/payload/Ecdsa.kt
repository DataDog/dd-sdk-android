/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

import java.math.BigInteger
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec

/**
 * Signature algorithms and verification. The table is libdd-rc `ALLOWED_SIGNATURE_ALGORITHMS`
 * (webpki with aws-lc-rs). The platform (`java.security`) does the math. This code checks the
 * encodings first, so that all providers see the same accepted inputs.
 */
internal object Ecdsa {

    enum class Algorithm(val jcaName: String, val keyType: String, val curveOid: ByteArray?, val pointBytes: Int) {
        ECDSA_P256_SHA256("SHA256withECDSA", "EC", P256, 65),
        ECDSA_P256_SHA384("SHA384withECDSA", "EC", P256, 65),
        ECDSA_P256_SHA512("SHA512withECDSA", "EC", P256, 65),
        ECDSA_P384_SHA256("SHA256withECDSA", "EC", P384, 97),
        ECDSA_P384_SHA384("SHA384withECDSA", "EC", P384, 97),
        ECDSA_P384_SHA512("SHA512withECDSA", "EC", P384, 97),
        ECDSA_P521_SHA256("SHA256withECDSA", "EC", P521, 133),
        ECDSA_P521_SHA384("SHA384withECDSA", "EC", P521, 133),
        ECDSA_P521_SHA512("SHA512withECDSA", "EC", P521, 133),
        ED25519("Ed25519", "Ed25519", null, 32),
        RSA_PKCS1_SHA256("SHA256withRSA", "RSA", null, 0),
        RSA_PKCS1_SHA384("SHA384withRSA", "RSA", null, 0),
        RSA_PKCS1_SHA512("SHA512withRSA", "RSA", null, 0)
    }

    private class Entry(val algorithm: Algorithm, val keyAlg: ByteArray, val sigAlg: ByteArray)

    /**
     * (algorithm, public key AlgorithmIdentifier content, signature AlgorithmIdentifier
     * content), in the libdd-rc order. webpki compares these bytes exactly.
     */
    private val TABLE: List<Entry> by lazy {
        val ecP256 = bytes(6, 7, 42, 134, 72, 206, 61, 2, 1, 6, 8, 42, 134, 72, 206, 61, 3, 1, 7)
        val ecP384 = bytes(6, 7, 42, 134, 72, 206, 61, 2, 1, 6, 5, 43, 129, 4, 0, 34)
        val ecP521 = bytes(6, 7, 42, 134, 72, 206, 61, 2, 1, 6, 5, 43, 129, 4, 0, 35)
        val sha256 = bytes(6, 8, 42, 134, 72, 206, 61, 4, 3, 2)
        val sha384 = bytes(6, 8, 42, 134, 72, 206, 61, 4, 3, 3)
        val sha512 = bytes(6, 8, 42, 134, 72, 206, 61, 4, 3, 4)
        val ed25519 = bytes(6, 3, 43, 101, 112)
        val rsa = bytes(6, 9, 42, 134, 72, 134, 247, 13, 1, 1, 1, 5, 0)
        val rsa256 = bytes(6, 9, 42, 134, 72, 134, 247, 13, 1, 1, 11, 5, 0)
        val rsa384 = bytes(6, 9, 42, 134, 72, 134, 247, 13, 1, 1, 12, 5, 0)
        val rsa512 = bytes(6, 9, 42, 134, 72, 134, 247, 13, 1, 1, 13, 5, 0)
        listOf(
            Entry(Algorithm.ECDSA_P256_SHA256, ecP256, sha256),
            Entry(Algorithm.ECDSA_P256_SHA384, ecP256, sha384),
            Entry(Algorithm.ECDSA_P256_SHA512, ecP256, sha512),
            Entry(Algorithm.ECDSA_P384_SHA256, ecP384, sha256),
            Entry(Algorithm.ECDSA_P384_SHA384, ecP384, sha384),
            Entry(Algorithm.ECDSA_P384_SHA512, ecP384, sha512),
            Entry(Algorithm.ECDSA_P521_SHA256, ecP521, sha256),
            Entry(Algorithm.ECDSA_P521_SHA384, ecP521, sha384),
            Entry(Algorithm.ECDSA_P521_SHA512, ecP521, sha512),
            Entry(Algorithm.ED25519, ed25519, ed25519),
            Entry(Algorithm.RSA_PKCS1_SHA256, rsa, rsa256),
            Entry(Algorithm.RSA_PKCS1_SHA384, rsa, rsa384),
            Entry(Algorithm.RSA_PKCS1_SHA512, rsa, rsa512),
            // The RSA signature AlgorithmIdentifiers without the NULL parameter.
            Entry(Algorithm.RSA_PKCS1_SHA256, rsa, rsa256.copyOf(11)),
            Entry(Algorithm.RSA_PKCS1_SHA384, rsa, rsa384.copyOf(11)),
            Entry(Algorithm.RSA_PKCS1_SHA512, rsa, rsa512.copyOf(11))
        )
    }

    /** webpki `verify_signed_data`: the algorithm for these AlgorithmIdentifier contents, or null. */
    fun select(signatureAlgorithm: Tlv, keyAlgorithm: Tlv): Algorithm? =
        TABLE.firstOrNull {
            signatureAlgorithm.valueEquals(it.sigAlg) && keyAlgorithm.valueEquals(it.keyAlg)
        }?.algorithm

    /**
     * Verifies [signature] over [message]. [key] is the content of the subjectPublicKey BIT
     * STRING: an uncompressed SEC1 point for ECDSA, 32 bytes for Ed25519, an RSAPublicKey for
     * RSA (2048 to 8192 bits). ECDSA signatures are ASN.1 DER. It never throws.
     */
    fun verify(algorithm: Algorithm, key: ByteArray, message: ByteArray, signature: ByteArray): Boolean = try {
        val publicKey = publicKey(algorithm, key)
        if (publicKey != null && encodingOk(algorithm, publicKey, signature)) {
            val verifier = Signature.getInstance(algorithm.jcaName)
            verifier.initVerify(publicKey)
            verifier.update(message)
            verifier.verify(signature)
        } else {
            false
        }
    } catch (e: java.security.GeneralSecurityException) {
        false
    } catch (e: RuntimeException) {
        // Some providers throw unchecked exceptions for bad inputs.
        false
    }

    private fun publicKey(algorithm: Algorithm, key: ByteArray): PublicKey? {
        val spki = when (algorithm.keyType) {
            "EC" -> {
                if (key.size != algorithm.pointBytes || key[0].toInt() != 0x04) return null
                der(
                    0x30,
                    der(0x30, der(0x06, EC_PUBLIC_KEY), der(0x06, algorithm.curveOid!!)),
                    der(
                        0x03,
                        byteArrayOf(0) + key
                    )
                )
            }
            "Ed25519" -> {
                if (key.size != 32) return null
                der(0x30, der(0x30, der(0x06, ED25519_OID)), der(0x03, byteArrayOf(0) + key))
            }
            else -> der(0x30, der(0x30, der(0x06, RSA_OID), byteArrayOf(0x05, 0x00)), der(0x03, byteArrayOf(0) + key))
        }
        val k = KeyFactory.getInstance(algorithm.keyType).generatePublic(X509EncodedKeySpec(spki))
        if (k is RSAPublicKey && k.modulus.bitLength() !in 2048..8192) return null
        return k
    }

    private fun encodingOk(algorithm: Algorithm, key: PublicKey, signature: ByteArray): Boolean = when (key) {
        is ECPublicKey -> isStrictDerSignature(signature, key.params.order)
        // aws-lc requires a signature of exactly the modulus length.
        is RSAPublicKey -> signature.size == (key.modulus.bitLength() + 7) / 8
        else -> algorithm != Algorithm.ED25519 || signature.size == 64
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

    // OID values: id-ecPublicKey, the named curves, Ed25519, rsaEncryption.
    private val EC_PUBLIC_KEY = bytes(0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x02, 0x01)
    private val P256 get() = bytes(0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x03, 0x01, 0x07)
    private val P384 get() = bytes(0x2B, 0x81, 0x04, 0x00, 0x22)
    private val P521 get() = bytes(0x2B, 0x81, 0x04, 0x00, 0x23)
    private val ED25519_OID = bytes(0x2B, 0x65, 0x70)
    private val RSA_OID = bytes(0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x01)

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** A DER TLV with a definite length. */
    private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { acc, p -> acc + p }
        val n = body.size
        val len = when {
            n < 0x80 -> byteArrayOf(n.toByte())
            n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
            else -> byteArrayOf(0x82.toByte(), (n ushr 8).toByte(), n.toByte())
        }
        return byteArrayOf(tag.toByte()) + len + body
    }
}
