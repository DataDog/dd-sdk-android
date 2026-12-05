/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import com.datadog.android.flags.internal.signing.rfc9421.ResponseSigningV1
import okio.Buffer
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * The bridge to the optional `dd-sdk-android-flags-rust` module: the libdd-rc option A verify core (`ddrc-webpki`)
 * through JNI. This module does not depend on that module, so the bridge finds its class by name.
 *
 * The core verifies the RC `DetachedSignature` protocol: it finds the leaf by its SKI, builds the path from AKI to SKI
 * under the root, and runs webpki (chain signatures, validity at the clock, basic constraints, name constraints, the
 * codeSigning EKU when the leaf has an EKU, and the name match with the host). Then it verifies the message signature
 * with the leaf key. It runs after [CertificateChainVerifier] and the RFC 9421 checks accept the response, as a second
 * verifier: it does not replace them.
 */
internal class RustChainVerifier(private val nativeVerify: Method) {

    /** Returns a [Kind] number of the core; [failure] maps the others. A JNI call that throws is `unavailable-crypto`. */
    @Suppress("LongParameterList") // The JNI entry point has these inputs.
    fun verify(
        root: ByteArray,
        certificates: List<ByteArray>,
        host: String,
        now: Long,
        message: ByteArray,
        envelope: ByteArray
    ): Int = try {
        nativeVerify.invoke(
            null,
            certificateList(listOf(root)),
            certificateList(certificates),
            host.toByteArray(Charsets.US_ASCII),
            now,
            message,
            envelope
        ) as? Int ?: CALL_FAILED
    } catch (_: IllegalAccessException) {
        CALL_FAILED
    } catch (_: IllegalArgumentException) {
        CALL_FAILED
    } catch (_: InvocationTargetException) {
        CALL_FAILED
    }

    /** The result numbers of the core (`ddrc_thin::Kind`) and of the JNI entry point. */
    @Suppress("MagicNumber") // FFI contract numbers.
    object Kind {
        const val ACCEPTED = 0
        const val CERT_EXPIRED = 8
        const val CERT_FUTURE_VALIDITY = 9
        const val LEAF_NAME_MISMATCH = 10
        const val CHAIN_NAME_CONSTRAINT = 11
        const val SIGNATURE = 17
        const val INVALID_ARGUMENT = 18
        const val INTERNAL_ERROR = 21
        const val CALLBACK_MISSING = 22
    }

    companion object {
        const val CLASS_NAME = "com.datadog.android.flags.internal.signing.RustVerifier"
        private const val CALL_FAILED = -1
        private const val FIELD_CERT_ID = 0x0a
        private const val FIELD_SIGNATURE = 0x12
        private const val MAX_SINGLE_BYTE_LENGTH = 127
        private const val BYTE_MASK = 0xff
        private const val BYTE_BITS = 8
        private const val LENGTH_BYTES = 4
        private const val RAW_SIGNATURE_BYTES = 64
        private const val SIGN_BIT = 0x80
        private const val INTEGER_TAG = 0x02
        private const val OCTET_STRING_TAG = 0x04
        private const val SEQUENCE_TAG = 0x30
        private const val EXTENSIONS_TAG = 0xa3

        // The OID contents (without tag and length) of subjectKeyIdentifier 2.5.29.14.
        private val SUBJECT_KEY_ID_OID = signingHex("551d0e")

        /** The core, or null when the module or its native library is not in the app; never retried. */
        val instance: RustChainVerifier? by lazy { load() }

        /**
         * The reason and rule code of a result other than [Kind.ACCEPTED]. Invalid arguments, an internal error (a
         * panic), a missing callback and a failed JNI call are `unavailable-crypto`: a fault of the verifier, not of a
         * certificate. The Kotlin checks run first, so a reject here is a known Rust gap or a disagreement.
         */
        fun failure(kind: Int): Pair<ResponseSigningFailureReason, String> = when (kind) {
            Kind.SIGNATURE -> ResponseSigningFailureReason.INVALID_SIGNATURE to ResponseSigningV1.SIGNATURE_MISMATCH
            Kind.CERT_EXPIRED, Kind.CERT_FUTURE_VALIDITY ->
                ResponseSigningFailureReason.EXPIRED_PROOF to CertificateChainVerifier.CERTIFICATE_TIME
            Kind.CHAIN_NAME_CONSTRAINT ->
                ResponseSigningFailureReason.INVALID_CERTIFICATE to CertificateChainVerifier.NAME_CONSTRAINTS_PERMITTED
            Kind.LEAF_NAME_MISMATCH ->
                ResponseSigningFailureReason.INVALID_CERTIFICATE to CertificateChainVerifier.LEAF_SITE_HOST
            Kind.INVALID_ARGUMENT, Kind.INTERNAL_ERROR, Kind.CALLBACK_MISSING, CALL_FAILED ->
                ResponseSigningFailureReason.UNAVAILABLE_CRYPTO to CertificateChainVerifier.CRYPTO_PROVIDER
            else -> ResponseSigningFailureReason.INVALID_CERTIFICATE to CertificateChainVerifier.CHAIN_LINK
        }

        /**
         * The DER `ECDSA-Sig-Value` of a raw `r || s` signature. [ResponseSigningV1.verifySignature] already accepted
         * its length, range and low s.
         */
        fun derSignature(raw: ByteArray): ByteArray {
            signingCheck(raw.size == RAW_SIGNATURE_BYTES, ResponseSigningV1.SIGNATURE_LENGTH)
            val half = RAW_SIGNATURE_BYTES / 2
            val integers = derInteger(signingSlice(raw, 0, half)) + derInteger(signingSlice(raw, half, raw.size))
            return byteArrayOf(SEQUENCE_TAG.toByte(), integers.size.toByte()) + integers
        }

        /** The subjectKeyIdentifier of a DER certificate, or empty: the core then finds no leaf. */
        fun subjectKeyId(certificate: ByteArray): ByteArray {
            val tbs = SigningDer.read(certificate).sequence()[0].sequence()
            val extensions = tbs.lastOrNull()?.takeIf { it.tag == EXTENSIONS_TAG }?.children?.firstOrNull()
            val extension = extensions?.sequence()?.firstOrNull { field ->
                field.sequence().firstOrNull()?.value?.contentEquals(SUBJECT_KEY_ID_OID) == true
            }
            val identifier = extension?.sequence()?.lastOrNull()?.value?.let { SigningDer.read(it) }
            return identifier?.takeIf { it.tag == OCTET_STRING_TAG }?.value ?: ByteArray(0)
        }

        private fun derInteger(value: ByteArray): ByteArray {
            var start = 0
            while (start < value.size - 1 && value[start] == 0.toByte()) start++
            val magnitude = signingSlice(value, start, value.size)
            val content = if (magnitude[0].toInt() and SIGN_BIT != 0) byteArrayOf(0) + magnitude else magnitude
            return byteArrayOf(INTEGER_TAG.toByte(), content.size.toByte()) + content
        }

        /** A serialized `rc.x509.signature.v1.DetachedSignature`: `cert_id` (field 1), then `signature` (field 2). */
        fun envelope(certId: ByteArray, signature: ByteArray): ByteArray {
            signingCheck(
                certId.size <= MAX_SINGLE_BYTE_LENGTH && signature.size <= MAX_SINGLE_BYTE_LENGTH,
                CertificateChainVerifier.CRYPTO_PROVIDER
            )
            return Buffer()
                .writeByte(FIELD_CERT_ID).writeByte(certId.size).write(certId)
                .writeByte(FIELD_SIGNATURE).writeByte(signature.size).write(signature)
                .signingBytes(CertificateChainVerifier.CRYPTO_PROVIDER)
        }

        /** The FFI certificate list: each DER certificate after its 4-byte little-endian length. */
        private fun certificateList(certificates: List<ByteArray>): ByteArray {
            val buffer = Buffer()
            certificates.forEach { certificate ->
                for (index in 0 until LENGTH_BYTES) {
                    buffer.writeByte((certificate.size ushr (BYTE_BITS * index)) and BYTE_MASK)
                }
                buffer.write(certificate)
            }
            return buffer.signingBytes(CertificateChainVerifier.CRYPTO_PROVIDER)
        }

        private fun load(): RustChainVerifier? = try {
            val type = Class.forName(CLASS_NAME)
            val bytes = ByteArray::class.java
            val method = type.getMethod(
                "nativeVerify",
                bytes,
                bytes,
                bytes,
                Long::class.javaPrimitiveType,
                bytes,
                bytes
            )
            val loaded = type.getMethod("isLoaded").invoke(null) == true
            if (loaded) RustChainVerifier(method) else null
        } catch (_: IllegalAccessException) {
            null
        } catch (_: InvocationTargetException) {
            null
        } catch (_: ClassNotFoundException) {
            null
        } catch (_: NoSuchMethodException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: NullPointerException) {
            null
        } catch (_: LinkageError) {
            // The class is there, but its native library is not (another ABI) or does not load.
            null
        }
    }
}
