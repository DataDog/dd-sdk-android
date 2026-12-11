/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.rfc9421

import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.NoSuchAlgorithmException
import java.security.Provider
import java.security.ProviderException
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp

/**
 * The JCA provider for the response signature, chosen by name and never by position: an app can insert its own
 * provider at position 1, and `getInstance(algorithm)` would then use it.
 *
 * - On Android it is `AndroidOpenSSL` (Conscrypt, on BoringSSL), the platform provider on API 23 and later. It gives
 *   the same BoringSSL ECDSA on every API level and never uses Bouncy Castle (`BC`) or an app provider.
 * - On a desktop JVM (unit tests only) it is `SunEC`.
 */
internal val DEFAULT_SIGNING_PROVIDER: String =
    if (System.getProperty("java.vendor")?.contains("Android") == true) "AndroidOpenSSL" else "SunEC"

/** The order n of the P-256 group, big-endian. */
@Suppress("UnsafeThirdPartyFunctionCall") // A constant hex value never throws.
internal val P256_N: ByteArray =
    "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551".decodeHex().toByteArray()

/** floor(n / 2), big-endian: the largest low-s value. */
@Suppress("UnsafeThirdPartyFunctionCall") // A constant hex value never throws.
internal val P256_HALF_N: ByteArray =
    "7fffffff800000007fffffffffffffffde737d56d38bcf4279dce5617e3192a8".decodeHex().toByteArray()

/** The P-256 domain parameters (SEC 2 secp256r1): the prime p, the coefficients a and b, and the base point G. */
private val P256_P = unsignedHex("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff")
private val P256_A = unsignedHex("ffffffff00000001000000000000000000000000fffffffffffffffffffffffc")
private val P256_B = unsignedHex("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b")
private val P256_GX = unsignedHex("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296")
private val P256_GY = unsignedHex("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5")

@Suppress("UnsafeThirdPartyFunctionCall") // A positive signum with any bytes never throws.
private val P256_ORDER = BigInteger(1, P256_N)

@Suppress("UnsafeThirdPartyFunctionCall") // A constant hex value never throws.
private fun unsignedHex(hex: String): BigInteger = BigInteger(1, hex.decodeHex().toByteArray())

/** True when [key] is an EC key on P-256: every domain parameter matches, and the cofactor is 1. */
private fun isP256(key: PublicKey): Boolean {
    val params = (key as? ECPublicKey)?.params ?: return false
    val curve = params.curve
    return (curve.field as? ECFieldFp)?.p == P256_P &&
        curve.a == P256_A &&
        curve.b == P256_B &&
        params.generator.affineX == P256_GX &&
        params.generator.affineY == P256_GY &&
        params.order == P256_ORDER &&
        params.cofactor == 1
}

/** Compares unsigned bytes left to right, then the length: the numeric order of big-endian values of one length. */
internal fun signingCompare(a: ByteArray, b: ByteArray): Int {
    for (i in 0 until minOf(a.size, b.size)) {
        val difference = (a[i].toInt() and BYTE_MASK) - (b[i].toInt() and BYTE_MASK)
        if (difference != 0) return difference
    }
    return a.size - b.size
}

@Suppress("UnsafeThirdPartyFunctionCall") // Offset 0 and the full length are always in range.
internal fun ByteArray.toBase64(): String = toByteString().base64()

@Suppress("UnsafeThirdPartyFunctionCall") // Offset 0 and the full length are always in range.
internal fun ByteArray.sha256(): ByteArray = toByteString().sha256().toByteArray()

/** The padded standard base64 length of [bytes] bytes. */
@Suppress("MagicNumber") // Base64 encodes 3 bytes in 4 characters.
internal fun base64Length(bytes: Int): Int = ((bytes + 2) / 3) * 4

/** Canonical standard base64 with padding, of at most [max] decoded bytes; else [rule]. */
internal fun canonicalBase64(value: String, max: Int, rule: String): ByteArray {
    v1Check(value.isNotEmpty() && value.length <= base64Length(max), rule)
    val decoded = value.decodeBase64() ?: v1Failure(rule)
    v1Check(decoded.size <= max && decoded.base64() == value, rule)
    return decoded.toByteArray()
}

/**
 * ECDSA P-256 SHA-256 over [message], with a DER [signature]. A missing [provider] or algorithm is
 * [ResponseSigningV1.CRYPTO_PROVIDER]. A [key] that is not on P-256 gives false: the profile has no rule for the key
 * type, so a wrong key fails as a signature that does not verify.
 */
internal fun verifySignature(
    provider: Provider?,
    key: PublicKey,
    message: ByteArray,
    signature: ByteArray
): Boolean {
    // A Signature object is not thread-safe, so each check gets its own.
    val verifier = try {
        Signature.getInstance("SHA256withECDSA", provider ?: v1Failure(ResponseSigningV1.CRYPTO_PROVIDER))
    } catch (exception: NoSuchAlgorithmException) {
        v1Failure(ResponseSigningV1.CRYPTO_PROVIDER, exception)
    }
    if (!isP256(key)) return false
    return try {
        verifier.initVerify(key)
        verifier.update(message)
        verifier.verify(signature)
    } catch (_: GeneralSecurityException) {
        false
    } catch (_: ProviderException) {
        false
    }
}

private const val BYTE_MASK = 0xff
