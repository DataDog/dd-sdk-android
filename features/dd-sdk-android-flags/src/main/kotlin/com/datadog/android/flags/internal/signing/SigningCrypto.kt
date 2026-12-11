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
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * A bounded validation failure of [rule]. It is not an [IllegalArgumentException], so a catch of a third-party
 * exception never catches it by accident.
 */
internal class SigningCheckException(val rule: SigningRule) : RuntimeException("Invalid signing input: ${rule.code}")

internal fun signingCheck(condition: Boolean, rule: SigningRule) {
    if (!condition) signingFailure(rule)
}

@Suppress("ThrowingInternalException") // Every signing entry point catches this bounded validation failure.
internal fun signingFailure(rule: SigningRule): Nothing = throw SigningCheckException(rule)

@Suppress("UnsafeThirdPartyFunctionCall") // Safe: the default bounds are the whole array.
internal fun ByteArray.signingBytes(): ByteString = toByteString()

internal fun signingHex(value: String): ByteArray = try {
    value.decodeHex().toByteArray()
} catch (_: IllegalArgumentException) {
    signingFailure(SigningRule.CERTIFICATE_ENCODING)
}

internal fun signingSlice(value: ByteArray, start: Int, end: Int): ByteArray {
    signingCheck(start >= 0 && end >= start && end <= value.size, SigningRule.CERTIFICATE_ENCODING)
    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the check above makes end - start non-negative.
    return ByteArray(end - start) { value[start + it] }
}

/** The anchor id of a root: the padded base64 SHA-256 of its DER SubjectPublicKeyInfo (the HPKP `pin-sha256`). */
internal fun signingAnchor(spki: ByteArray): String = spki.signingBytes().sha256().base64()

/**
 * The order n of the P-256 (secp256r1) group, big-endian. Source: SEC 2 v2 §2.4.2 and FIPS 186-4 §D.1.2.3.
 * The ECDSA signature values r and s must be in 1 to n - 1 (SEC 1 v2 §4.1.4).
 */
internal val P256_N: ByteArray = signingHex("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551")

/**
 * Compares unsigned bytes left to right, then the length. Kotlin `Byte` is signed (0x80 is -128), so each byte
 * is masked to its unsigned value 0 to 255 first. `toByte()` would keep the signed order. This is the DER `SET OF`
 * order, and the numeric order of big-endian values of the same length.
 */
internal fun signingCompare(a: ByteArray, b: ByteArray): Int {
    for (i in 0 until minOf(a.size, b.size)) {
        val difference = (a[i].toInt() and UNSIGNED_BYTE_MASK) - (b[i].toInt() and UNSIGNED_BYTE_MASK)
        if (difference != 0) return difference
    }
    return a.size - b.size
}

/** The JCA algorithm names of the profile: P-256 keys and ECDSA with SHA-256 signatures. */
internal object SigningAlgorithm {
    const val KEY: String = "EC"
    const val SIGNATURE: String = "SHA256withECDSA"
}

/**
 * The one JCA provider for every response signing key and signature. It is chosen by name, never by position:
 * an app can insert its own provider at position 1, and `getInstance(algorithm)` would then use it.
 *
 * - On Android it is `AndroidOpenSSL` (Conscrypt, on BoringSSL). It is the platform provider on every API level
 *   that the SDK supports (23 and later). On API 23 to 28 the platform also has Bouncy Castle (`BC`) with ECDSA,
 *   and before API 29 Conscrypt is not updatable, so its version follows the OS. Pinning to `AndroidOpenSSL`
 *   gives the same BoringSSL ECDSA on every level and never uses `BC` or an app provider.
 *
 * The caller resolves [ANDROID] once with `Security.getProvider` and passes the instance to the verifier. If the
 * provider has no P-256 ECDSA, the verification fails closed with [SigningRule.CRYPTO_PROVIDER].
 */
internal object SigningProvider {
    const val ANDROID: String = "AndroidOpenSSL"

    fun unavailable(): Nothing = signingFailure(SigningRule.CRYPTO_PROVIDER)
}

/** The key of a DER SubjectPublicKeyInfo, or null if [provider] rejects it. */
internal fun signingPublicKey(spki: ByteArray, provider: Provider): PublicKey? = try {
    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: spki is not null, so the spec cannot throw.
    val spec = X509EncodedKeySpec(spki)
    KeyFactory.getInstance(SigningAlgorithm.KEY, provider).generatePublic(spec)
} catch (_: NoSuchAlgorithmException) {
    SigningProvider.unavailable()
} catch (_: GeneralSecurityException) {
    null
} catch (_: ProviderException) {
    null
}

private const val UNSIGNED_BYTE_MASK = 0xff
private const val MILLIS_PER_SECOND = 1000
private val TIME_RULE = SigningRule.CERTIFICATE_ENCODING

// RFC 5280 §4.1.2.5: UTCTime is YYMMDDHHMMSSZ and GeneralizedTime is YYYYMMDDHHMMSSZ, both in UTC with seconds.
private const val UTC_TIME_DIGITS = 12
private const val GENERALIZED_TIME_DIGITS = 14
private const val UTC_SUFFIX = 'Z'

// RFC 5280 §4.1.2.5.1: a UTCTime year YY of 50 or more is 19YY, and a year below 50 is 20YY.
private const val UTC_TIME_CENTURY_CUTOFF = 50
private const val CENTURY_19 = "19"
private const val CENTURY_20 = "20"
private const val UTC_TIME_YEAR_DIGITS = 2
private const val GENERALIZED_TIME_PATTERN = "yyyyMMddHHmmss'Z'"
private const val UTC_ZONE = "UTC"

/** A DER UTCTime or GeneralizedTime as unix seconds. A date that does not exist or is before 1970 is a failure. */
internal fun signingTime(value: SigningDer): Long = signingTime(value.tag, value.value)

/**
 * A DER UTCTime ([tag] [DerTag.UTC_TIME]) or GeneralizedTime ([tag] [DerTag.GENERALIZED_TIME]) content as unix
 * seconds. It uses the platform [SimpleDateFormat], not lenient, and checks the round trip, so that a date that does
 * not exist (for example February 30) fails. `java.time` needs API 26 or desugaring; the SDK supports API 23.
 */
internal fun signingTime(tag: Int, value: ByteArray): Long {
    signingCheck(tag == DerTag.UTC_TIME || tag == DerTag.GENERALIZED_TIME, TIME_RULE)
    val encoded = value.toString(Charsets.US_ASCII)
    val isUtcTime = tag == DerTag.UTC_TIME
    val digits = if (isUtcTime) UTC_TIME_DIGITS else GENERALIZED_TIME_DIGITS
    // Exactly [digits] ASCII digits, then `Z`: the length, the last character and the digit count.
    val isTimeShape = encoded.length == digits + 1 && encoded.endsWith(UTC_SUFFIX) &&
        encoded.count { it in '0'..'9' } == digits
    signingCheck(isTimeShape, TIME_RULE)
    val full = if (isUtcTime) {
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: after the shape check, the string has 13 characters.
        val year = encoded.take(UTC_TIME_YEAR_DIGITS).toIntOrNull() ?: signingFailure(TIME_RULE)
        (if (year >= UTC_TIME_CENTURY_CUTOFF) CENTURY_19 else CENTURY_20) + encoded
    } else {
        encoded
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: constant, non-null pattern, locale and zone id.
    val format = SimpleDateFormat(GENERALIZED_TIME_PATTERN, Locale.US).apply {
        isLenient = false
        timeZone = TimeZone.getTimeZone(UTC_ZONE)
    }
    val date = try {
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: full is not null; ParseException is handled.
        format.parse(full)
    } catch (_: ParseException) {
        null
    } ?: signingFailure(TIME_RULE)

    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: date is not null.
    val formatted = format.format(date)
    signingCheck(formatted == full && date.time >= 0, TIME_RULE)
    return date.time / MILLIS_PER_SECOND
}

/** ECDSA P-256 with SHA-256 over [message]; [signature] is a DER `ECDSA-Sig-Value`. */
internal fun verifySignature(provider: Provider, key: PublicKey, message: ByteArray, signature: ByteArray): Boolean =
    try {
        val verifier = try {
            Signature.getInstance(SigningAlgorithm.SIGNATURE, provider)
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
