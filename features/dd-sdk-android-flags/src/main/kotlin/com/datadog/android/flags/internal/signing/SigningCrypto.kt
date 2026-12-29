/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.NoSuchAlgorithmException
import java.security.Provider
import java.security.ProviderException
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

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

    fun unavailable(): Nothing = SigningRule.CRYPTO_PROVIDER.reject()
}

/** The ECDSA P-256 SHA-256 operations of the profile, on one JCA provider. */
internal object SigningCrypto {

    /**
     * The order n of the P-256 (secp256r1) group, big-endian. Source: SEC 2 v2 §2.4.2 and FIPS 186-4 §D.1.2.3.
     * The ECDSA signature values r and s must be in 1 to n - 1 (SEC 1 v2 §4.1.4).
     */
    private val P256_N: ByteArray = SigningBytes.fromHex(
        "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551"
    )

    /** The key of a DER SubjectPublicKeyInfo, or null if [provider] rejects it. */
    fun publicKey(spki: ByteArray, provider: Provider): PublicKey? = try {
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

    /** ECDSA P-256 with SHA-256 over [message]; [signature] is a DER `ECDSA-Sig-Value`. */
    fun verify(provider: Provider, key: PublicKey, message: ByteArray, signature: ByteArray): Boolean = try {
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

    /** A DER `ECDSA-Sig-Value` with 1 <= r, s < n. The check does not depend on the provider. */
    fun isStrictSignature(bytes: ByteArray): Boolean = try {
        val values = SigningDer.read(bytes).sequence()
        values.size == 2 && values.all { integer ->
            val size = integer.valueSize
            val start = if (size > 0 && integer.valueByte(0) == 0.toByte()) 1 else 0
            val value = integer.value()
            integer.tag == DerTag.INTEGER && size > 0 && value[0] >= 0 &&
                size - start in 1..P256_N.size && value.any { it != 0.toByte() } &&
                isBelowOrder(SigningBytes.slice(value, start, size))
        }
    } catch (_: SigningCheckException) {
        false
    }

    /** True if the minimal unsigned big-endian [value] is below the order n of the P-256 group. */
    private fun isBelowOrder(value: ByteArray): Boolean =
        value.size < P256_N.size || (value.size == P256_N.size && SigningBytes.compare(value, P256_N) < 0)
}
