/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.libddrc

import java.io.Closeable
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Verifies payloads signed by the Datadog Remote Config X.509 PKI, with
 * libdd-rc (`rc-x509-trust`) in native code.
 *
 * The instance is thread-safe. Call [close] to free the native memory.
 *
 * @param trustedRootsDer the trusted root certificates, DER. libdd-rc takes
 *   a fixed number of roots. This prototype supports exactly one.
 * @param endpointHostname the DC pin, for example `config.datadoghq.com`.
 *   The leaf certificate must have a DNS SAN equal to this value.
 * @throws IllegalArgumentException if a root does not parse, or the
 *   hostname is not a valid DNS name.
 */
class SignedPayloadVerifier(
    trustedRootsDer: List<ByteArray>,
    endpointHostname: String
) : Closeable {
    private val lock = ReentrantReadWriteLock()
    private var handle: Long =
        NativeBridge.nativeCreate(trustedRootsDer.toTypedArray(), endpointHostname)

    /**
     * Adds untrusted leaf and intermediate certificates (DER) to the
     * certificate cache. A certificate is trusted only when [verify] builds a
     * valid chain to a root.
     *
     * @return the number of certificates that did not parse and were skipped.
     */
    fun addCertificates(certificatesDer: List<ByteArray>): Int = lock.read {
        NativeBridge.nativeAddCertificates(checkOpen(), certificatesDer.toTypedArray())
    }

    /**
     * @param payload the exact signed bytes.
     * @param detachedSignature the `rc.x509.signature.v1.DetachedSignature`
     *   protobuf bytes (`cert_id` and `signature`).
     */
    fun verify(payload: ByteArray, detachedSignature: ByteArray): VerifyResult = lock.read {
        val error = NativeBridge.nativeVerify(checkOpen(), payload, detachedSignature)
            ?: return VerifyResult.Accepted
        val code = error.substringBefore('\n')
        VerifyResult.Rejected(
            kind = VerifyResult.Kind.fromLibddRcError(code),
            libddRcError = code,
            message = error.substringAfter('\n', "")
        )
    }

    override fun close() = lock.write {
        if (handle != 0L) {
            NativeBridge.nativeDestroy(handle)
            handle = 0L
        }
    }

    private fun checkOpen(): Long {
        check(handle != 0L) { "SignedPayloadVerifier is closed" }
        return handle
    }
}
