/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

import java.security.cert.CertPathValidator
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.PKIXCertPathChecker
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.util.Date

/**
 * A second check of a chain with the platform `CertPathValidator` (PKIX). On Android it
 * is the Bouncy Castle provider. On a desktop JVM it is the Sun provider.
 *
 * The explicit checks in [SignedPayloadVerifier] do not depend on this gate. The gate
 * is defense in depth: a chain must pass both.
 */
internal object PlatformPkix {

    /** Returns null if PKIX accepts the chain, or the error message. Tests can give another [validator]. */
    fun validate(
        leafFirst: List<ByteArray>,
        rootDer: ByteArray,
        timeMillis: Long,
        validator: CertPathValidator? = null
    ): String? = try {
        val factory = CertificateFactory.getInstance("X.509")
        fun x509(der: ByteArray) = factory.generateCertificate(der.inputStream()) as X509Certificate
        val path = factory.generateCertPath(leafFirst.map { x509(it) })
        val params = PKIXParameters(setOf(TrustAnchor(x509(rootDer), null)))
        params.isRevocationEnabled = false
        params.date = Date(timeMillis)
        params.addCertPathChecker(CheckedExtensions())
        (validator ?: CertPathValidator.getInstance("PKIX")).validate(path, params)
        null
    } catch (e: Exception) {
        e.toString()
    }

    /**
     * Marks the extensions that the explicit checks handle as processed, so that PKIX
     * does not reject a chain only because one of them is critical.
     */
    private class CheckedExtensions : PKIXCertPathChecker() {
        private val handled = setOf(
            "2.5.29.37", // extKeyUsage: checked by the EKU rule.
            "2.5.29.31" // cRLDistributionPoints: no CRLs are used, as in libdd-rc.
        )

        override fun init(forward: Boolean) = Unit

        override fun isForwardCheckingSupported(): Boolean = true

        override fun getSupportedExtensions(): MutableSet<String> = handled.toMutableSet()

        override fun check(cert: Certificate, unresolvedCritExts: MutableCollection<String>) {
            unresolvedCritExts.removeAll(handled)
        }
    }
}
