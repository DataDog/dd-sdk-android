/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.NoSuchAlgorithmException
import java.security.Provider
import java.security.ProviderException
import java.security.PublicKey
import java.security.Security
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * A bounded validation failure with its [rule] code. It is an [IllegalArgumentException], so that a caller that
 * catches malformed input also catches it.
 */
internal class SigningCheckException(val rule: String) : IllegalArgumentException("Invalid signing input: $rule")

internal fun signingCheck(condition: Boolean, rule: String) {
    if (!condition) signingFailure(rule)
}

@Suppress("ThrowingInternalException") // Every signing entry point catches this bounded validation failure.
internal fun signingFailure(rule: String): Nothing = throw SigningCheckException(rule)

internal fun ByteArray.signingBytes(): ByteString = try {
    toByteString()
} catch (_: IndexOutOfBoundsException) {
    signingFailure(CertificateChainVerifier.CERTIFICATE_ENCODING)
} catch (_: IllegalArgumentException) {
    signingFailure(CertificateChainVerifier.CERTIFICATE_ENCODING)
}

internal fun signingHex(value: String): ByteArray = try {
    value.decodeHex().toByteArray()
} catch (_: IllegalArgumentException) {
    signingFailure(CertificateChainVerifier.CERTIFICATE_ENCODING)
}

internal fun signingSlice(value: ByteArray, start: Int, end: Int): ByteArray {
    signingCheck(start >= 0 && end >= start && end <= value.size, CertificateChainVerifier.CERTIFICATE_ENCODING)
    return try {
        ByteArray(end - start) { value[start + it] }
    } catch (_: NegativeArraySizeException) {
        signingFailure(CertificateChainVerifier.CERTIFICATE_ENCODING)
    }
}

/** The anchor id of a root: the padded base64 SHA-256 of its DER SubjectPublicKeyInfo (the HPKP `pin-sha256`). */
internal fun signingAnchor(spki: ByteArray): String = spki.signingBytes().sha256().base64()

/** The order n of the P-256 group, big-endian. */
internal val P256_N: ByteArray = signingHex("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551")

/**
 * Compares unsigned bytes left to right, then the length. This is the DER `SET OF` order, and the numeric order of
 * big-endian values of the same length.
 */
internal fun signingCompare(a: ByteArray, b: ByteArray): Int {
    for (i in 0 until minOf(a.size, b.size)) {
        val difference = (a[i].toInt() and BYTE_MASK) - (b[i].toInt() and BYTE_MASK)
        if (difference != 0) return difference
    }
    return a.size - b.size
}

/**
 * The one JCA provider for every response signing key and signature. It is chosen by name, never by position:
 * an app can insert its own provider at position 1, and `getInstance(algorithm)` would then use it.
 *
 * - On Android it is `AndroidOpenSSL` (Conscrypt, on BoringSSL). It is the platform provider on every API level
 *   that the SDK supports (23 and later). On API 23 to 28 the platform also has Bouncy Castle (`BC`) with ECDSA,
 *   and before API 29 Conscrypt is not updatable, so its version follows the OS. Pinning to `AndroidOpenSSL`
 *   gives the same BoringSSL ECDSA on every level and never uses `BC` or an app provider.
 * - On a desktop JVM (unit tests only) it is `SunEC`.
 *
 * If the provider is missing, the verification fails closed with the rule
 * [CertificateChainVerifier.CRYPTO_PROVIDER].
 */
internal object SigningProvider {
    const val ANDROID: String = "AndroidOpenSSL"
    const val JVM: String = "SunEC"

    val defaultName: String =
        if (System.getProperty("java.vendor")?.contains("Android") == true) ANDROID else JVM

    fun get(name: String): Provider = Security.getProvider(name) ?: unavailable()

    fun unavailable(): Nothing = signingFailure(CertificateChainVerifier.CRYPTO_PROVIDER)
}

/** The key of a DER SubjectPublicKeyInfo, or null if [provider] rejects it. */
internal fun signingPublicKey(spki: ByteArray, provider: Provider): PublicKey? = try {
    KeyFactory.getInstance("EC", provider).generatePublic(X509EncodedKeySpec(spki))
} catch (_: NoSuchAlgorithmException) {
    SigningProvider.unavailable()
} catch (_: GeneralSecurityException) {
    null
} catch (_: ProviderException) {
    null
} catch (_: NullPointerException) {
    null
}

private const val BYTE_MASK = 0xff
private const val UTC_TIME_TAG = 23
private const val GENERALIZED_TIME_TAG = 24
private const val UTC_TIME_CENTURY_CUTOFF = 50
private const val MILLIS_PER_SECOND = 1000
private const val TIME_RULE = CertificateChainVerifier.CERTIFICATE_ENCODING
private val UTC_TIME = Regex("[0-9]{12}Z")
private val GENERALIZED_TIME = Regex("[0-9]{14}Z")

/** A DER UTCTime or GeneralizedTime as unix seconds. A date that does not exist or is before 1970 is a failure. */
internal fun signingTime(value: SigningDer): Long = signingTime(value.tag, value.value)

/** A DER UTCTime ([tag] 23) or GeneralizedTime ([tag] 24) content as unix seconds. */
internal fun signingTime(tag: Int, value: ByteArray): Long = try {
    signingCheck(tag == UTC_TIME_TAG || tag == GENERALIZED_TIME_TAG, TIME_RULE)
    val encoded = value.toString(Charsets.US_ASCII)
    signingCheck(encoded.matches(if (tag == UTC_TIME_TAG) UTC_TIME else GENERALIZED_TIME), TIME_RULE)
    val full = if (tag == UTC_TIME_TAG) {
        val year = encoded.take(2).toIntOrNull() ?: signingFailure(TIME_RULE)
        (if (year >= UTC_TIME_CENTURY_CUTOFF) "19" else "20") + encoded
    } else {
        encoded
    }
    val format = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
        isLenient = false
        timeZone = TimeZone.getTimeZone("UTC")
    }
    val date = format.parse(full) ?: signingFailure(TIME_RULE)
    signingCheck(format.format(date) == full && date.time >= 0, TIME_RULE)
    date.time / MILLIS_PER_SECOND
} catch (_: ParseException) {
    signingFailure(TIME_RULE)
} catch (_: IllegalArgumentException) {
    signingFailure(TIME_RULE)
} catch (_: NullPointerException) {
    signingFailure(TIME_RULE)
}

/** ECDSA P-256 with SHA-256 over [message]; [signature] is a DER `ECDSA-Sig-Value`. */
internal fun verifySignature(provider: Provider, key: PublicKey, message: ByteArray, signature: ByteArray): Boolean =
    try {
        val verifier = try {
            Signature.getInstance("SHA256withECDSA", provider)
        } catch (_: NoSuchAlgorithmException) {
            SigningProvider.unavailable()
        }
        verifier.initVerify(key)
        verifier.update(message)
        verifier.verify(signature)
    } catch (_: GeneralSecurityException) {
        false
    } catch (_: ProviderException) {
        false
    }
