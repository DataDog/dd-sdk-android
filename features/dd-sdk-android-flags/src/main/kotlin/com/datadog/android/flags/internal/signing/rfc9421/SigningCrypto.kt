/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.rfc9421

import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import java.security.GeneralSecurityException
import java.security.NoSuchAlgorithmException
import java.security.ProviderException
import java.security.PublicKey
import java.security.Security
import java.security.Signature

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

@Suppress("UnsafeThirdPartyFunctionCall") // Offset 0 and the full length are always in range.
internal fun ByteArray.hex(): String = toByteString().hex()

/** Canonical standard base64 with padding, of at most [max] decoded bytes; else [rule]. */
@Suppress("MagicNumber") // Base64 encodes 3 bytes in 4 characters.
internal fun canonicalBase64(value: String, max: Int, rule: String): ByteArray {
    v1Check(value.isNotEmpty() && value.length <= ((max + 2) / 3) * 4, rule)
    val decoded = value.decodeBase64() ?: v1Failure(rule)
    v1Check(decoded.size <= max && decoded.base64() == value, rule)
    return decoded.toByteArray()
}

/**
 * ECDSA P-256 SHA-256 over [message], with a DER [signature]. A missing provider or algorithm is
 * [ResponseSigningV1.CRYPTO_PROVIDER].
 */
internal fun verifySignature(
    providerName: String,
    key: PublicKey,
    message: ByteArray,
    signature: ByteArray
): Boolean {
    val provider = Security.getProvider(providerName) ?: v1Failure(ResponseSigningV1.CRYPTO_PROVIDER)
    val verifier = try {
        Signature.getInstance("SHA256withECDSA", provider)
    } catch (exception: NoSuchAlgorithmException) {
        v1Failure(ResponseSigningV1.CRYPTO_PROVIDER, exception)
    }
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
