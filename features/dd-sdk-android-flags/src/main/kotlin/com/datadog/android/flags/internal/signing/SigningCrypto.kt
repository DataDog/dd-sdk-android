/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import java.io.IOException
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

internal fun signingCheck(
    condition: Boolean,
    reason: ResponseSigningFailureReason = ResponseSigningFailureReason.INVALID_PROOF,
    rule: String? = null
) {
    if (!condition) signingFailure(reason, rule = rule)
}

@Suppress("ThrowingInternalException") // Every signing entrypoint catches this bounded validation failure.
internal fun signingFailure(
    reason: ResponseSigningFailureReason = ResponseSigningFailureReason.INVALID_PROOF,
    cause: Throwable? = null,
    rule: String? = null
): Nothing = throw SigningCheckException(reason, cause, rule)

internal fun ByteArray.signingBytes(): ByteString = try {
    toByteString()
} catch (_: IndexOutOfBoundsException) {
    signingFailure()
} catch (_: IllegalArgumentException) {
    signingFailure()
}

internal fun Buffer.signingBytes(): ByteArray = try {
    readByteArray()
} catch (_: IOException) {
    signingFailure()
} catch (_: IllegalArgumentException) {
    signingFailure()
}

internal fun signingHex(value: String): ByteArray = try {
    value.decodeHex().toByteArray()
} catch (_: IllegalArgumentException) {
    signingFailure()
}

internal fun signingSlice(value: ByteArray, start: Int, end: Int): ByteArray {
    signingCheck(start >= 0 && end >= start && end <= value.size)
    return try {
        ByteArray(end - start) { value[start + it] }
    } catch (_: NegativeArraySizeException) {
        signingFailure()
    }
}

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
 * If the provider is missing, the verification fails closed with [ResponseSigningFailureReason.UNAVAILABLE_CRYPTO]
 * and the rule [ResponseSigningV1.CRYPTO_PROVIDER].
 */
internal object SigningProvider {
    const val ANDROID = "AndroidOpenSSL"
    const val JVM = "SunEC"

    private val isAndroid: Boolean = System.getProperty("java.vendor")?.contains("Android") == true

    /** Tests only: another provider name. */
    @Volatile
    internal var nameOverride: String? = null

    val name: String get() = nameOverride ?: if (isAndroid) ANDROID else JVM

    fun get(): Provider = Security.getProvider(name) ?: unavailable()

    fun unavailable(): Nothing =
        signingFailure(ResponseSigningFailureReason.UNAVAILABLE_CRYPTO, rule = ResponseSigningV1.CRYPTO_PROVIDER)
}

/** Read the profile directly; Android's X.509 parser rejects valid non-string subject attributes. */
internal fun signingPublicKey(spki: ByteArray): PublicKey = try {
    KeyFactory.getInstance("EC", SigningProvider.get()).generatePublic(X509EncodedKeySpec(spki))
} catch (_: NoSuchAlgorithmException) {
    SigningProvider.unavailable()
} catch (_: GeneralSecurityException) {
    signingFailure()
} catch (_: NullPointerException) {
    signingFailure()
} catch (_: ProviderException) {
    signingFailure()
}

private const val BYTE_MASK = 0xff
private const val UTC_TIME_TAG = 23
private const val GENERALIZED_TIME_TAG = 24
private const val UTC_TIME_CENTURY_CUTOFF = 50
private const val MILLIS_PER_SECOND = 1000

internal fun signingTime(value: SigningDer): Long = try {
    signingCheck(value.tag == UTC_TIME_TAG || value.tag == GENERALIZED_TIME_TAG)
    val encoded = value.value.toString(Charsets.US_ASCII)
    val full = if (value.tag == UTC_TIME_TAG) {
        val year = encoded.take(2).toIntOrNull() ?: signingFailure()
        (if (year >= UTC_TIME_CENTURY_CUTOFF) "19" else "20") + encoded
    } else {
        encoded
    }
    val format = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
        isLenient = false
        timeZone = TimeZone.getTimeZone("UTC")
    }
    val date = format.parse(full) ?: signingFailure()
    signingCheck(format.format(date) == full)
    date.time / MILLIS_PER_SECOND
} catch (_: ParseException) {
    signingFailure()
} catch (_: IllegalArgumentException) {
    signingFailure()
} catch (_: NullPointerException) {
    signingFailure()
}

internal fun verifySignature(key: PublicKey, message: ByteArray, signature: ByteArray): Boolean = try {
    val verifier = try {
        Signature.getInstance("SHA256withECDSA", SigningProvider.get())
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
