/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.ProviderException
import java.security.Security
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * The JNI class of the libdd-rc option A verify core (`ddrc-webpki`). The flags module finds this class by name
 * (`RustChainVerifier`), so it has no public API. The native library loads when the class initializes; if it does not
 * load, [isLoaded] is false and the flags module fails every signed response closed.
 */
internal object RustVerifier {

    private val loaded: Boolean = try {
        System.loadLibrary(LIBRARY)
        true
    } catch (_: SecurityException) {
        false
    } catch (_: UnsatisfiedLinkError) {
        // No library for this ABI.
        false
    } catch (_: NullPointerException) {
        false
    }

    /** True when the native library loaded; [nativeVerify] works only then. */
    @JvmStatic
    fun isLoaded(): Boolean = loaded

    /**
     * Verifies [payload] with the serialized `DetachedSignature` [envelope]. [roots] and [certs] are certificate lists:
     * each DER certificate after its 4-byte little-endian length. Returns a `ddrc_thin::Kind` number: 0 accepts.
     */
    @Suppress("LongParameterList") // The JNI contract of the core.
    @JvmStatic
    external fun nativeVerify(
        roots: ByteArray,
        certs: ByteArray,
        host: ByteArray,
        nowUnixSeconds: Long,
        payload: ByteArray,
        envelope: ByteArray
    ): Int

    /**
     * The crypto callback of the core: ECDSA P-256 with SHA-256 through `java.security.Signature`. [spkiPoint] is an
     * uncompressed SEC1 point and [derSignature] is an ASN.1 DER signature. Only native code calls this method.
     */
    @JvmStatic
    fun p256Verify(spkiPoint: ByteArray, message: ByteArray, derSignature: ByteArray): Boolean = try {
        // The same provider as the Kotlin verifier: chosen by name, so an app provider at position 1 is never used.
        val provider = Security.getProvider(if (isAndroid) ANDROID_PROVIDER else JVM_PROVIDER)
        if (provider == null || spkiPoint.size != POINT_BYTES) {
            false
        } else {
            val key = KeyFactory.getInstance("EC", provider)
                .generatePublic(X509EncodedKeySpec(P256_SPKI_PREFIX + spkiPoint))
            Signature.getInstance("SHA256withECDSA", provider).run {
                initVerify(key)
                update(message)
                verify(derSignature)
            }
        }
    } catch (_: GeneralSecurityException) {
        false
    } catch (_: ProviderException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: NullPointerException) {
        false
    }

    private const val LIBRARY = "ddrc_webpki_jni"
    private const val ANDROID_PROVIDER = "AndroidOpenSSL"
    private const val JVM_PROVIDER = "SunEC"
    private const val POINT_BYTES = 65

    private val isAndroid: Boolean = System.getProperty("java.vendor")?.contains("Android") == true

    // SubjectPublicKeyInfo of id-ecPublicKey with prime256v1, up to the BIT STRING of the 65-byte point.
    @Suppress("MagicNumber") // DER bytes.
    private val P256_SPKI_PREFIX = byteArrayOf(
        0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x02, 0x01, 0x06, 0x08,
        0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00
    )
}
