/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.decodeBase64

/**
 * One pinned root: its padded base64 DER [certificate] and its precomputed [anchor] (see [SigningBytes.anchor]). A
 * unit test checks that each shipped [anchor] matches its [certificate].
 */
internal class PinnedRoot(val certificate: String, val anchor: String) {
    /**
     * The parse of [certificate], or null if it is not base64. A root is a build constant, so the SDK parses it once,
     * on the first verification, and not on each response.
     */
    val parse: CertificateParse? by lazy {
        certificate.decodeBase64()?.toByteArray()?.let { SigningCertificateParser.tryParse(it, anchor = true) }
    }
}

/**
 * One signing environment: the flags endpoint [origin] (`https://` + authority, see
 * [ResponseSigningTrustRoots.origin]), its pinned [roots] and the [leafHost] that one leaf SAN dNSName must equal. A
 * null [origin] admits any origin; only test roots use it.
 */
internal class ResponseSigningEnvironment(
    val origin: String?,
    val roots: List<PinnedRoot>,
    val leafHost: String
)

/** The pinned trust anchors, per endpoint. Responses never supply or replace them. */
internal object ResponseSigningTrustRoots {

    /**
     * The Remote Config root R1 (libdd-rc `rc-x509-roots` `r1.crt`), `CN=Attestation Root R1, O=Datadog Inc.,
     * OU=Remote Config`, padded base64 DER (DER: the X.690 Distinguished Encoding Rules). A root CA certificate is
     * public data, not a secret: it holds no private key. The chain verifier pins it outside the system trust store,
     * so that verifyChain returns a leaf key only for a chain that ends at this root. Staging and every production
     * chain end at R1.
     * SHA-256 of the DER: `dd6943ca4f8395eb7ea2cccae04cab3274db9b4b5808d66ad89665ea2a04c681`.
     * Subject key identifier: `45165290ae19fe0ccb95f015e2921362d1bc26e6`, and the same value as its AKI.
     * Valid from 2026-05-26 to 2046-05-21.
     */
    const val R1_ROOT: String =
        "MIICADCCAaWgAwIBAgIUBk5sIl4XbuauwyNzh1hevGPnc/swCgYIKoZIzj0EAwIwTTEcMBoGA1UEAwwTQXR0ZXN0YXRpb24gUm9v" +
            "dCBSMTEVMBMGA1UECgwMRGF0YWRvZyBJbmMuMRYwFAYDVQQLDA1SZW1vdGUgQ29uZmlnMB4XDTI2MDUyNjA5MTUwOFoXDTQ2MDUy" +
            "MTA5MTUwOFowTTEcMBoGA1UEAwwTQXR0ZXN0YXRpb24gUm9vdCBSMTEVMBMGA1UECgwMRGF0YWRvZyBJbmMuMRYwFAYDVQQLDA1S" +
            "ZW1vdGUgQ29uZmlnMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEZIvKNQvhd0NlUA8NgBKaa20DZ6Pqf7s7uP8AJIxzihgIpAi5" +
            "G3v+t8+ecB58wWoiGwXbkgFW+ox5heVjBmoDXaNjMGEwHQYDVR0OBBYEFEUWUpCuGf4My5XwFeKSE2LRvCbmMB8GA1UdIwQYMBaA" +
            "FEUWUpCuGf4My5XwFeKSE2LRvCbmMA4GA1UdDwEB/wQEAwIBBjAPBgNVHRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0kAMEYCIQDz" +
            "DN/Aub8HLlbWQIYfwvdDKJBx7eCQjMvuQqOmFHOVcwIhAL6LmT+gT/cGnErlagI9JR7lCo3gpPBxZ4XCEI9QPRG6"

    /** The [SigningBytes.anchor] of [R1_ROOT], as the request header sends it. */
    const val R1_ROOT_ANCHOR: String = "twlRfpApRT3A+bC+jiK+aUHLEZyerKJ9KsNs1mUYDb4="

    private val R1 = PinnedRoot(R1_ROOT, R1_ROOT_ANCHOR)

    /**
     * The FFE staging flags server, which the SDK calls for [com.datadog.android.DatadogSite.STAGING]. Its origin is
     * the origin of `DatadogSite.STAGING.getFlagsEndpoint("compute")`; a unit test keeps the two equal.
     */
    val STAGING: ResponseSigningEnvironment = environment("https://compute.ff-cdn.datad0g.com", "ff-cdn.datad0g.com")

    /**
     * One environment for each flags origin that signs: the precompute host `compute.ff-cdn.<site>` and the legacy
     * host `preview.ff-cdn.<site>` of each site. Both hosts of a site share the signing leaf of its DC, so both name
     * the same leaf SAN host. Every origin pins R1. The origins are literals on purpose: a pin must not change when
     * the endpoint code changes. Add an origin only after its DC serves signed responses, and never take trust from a
     * response or from an overridden site. A custom or proxy endpoint has no environment.
     */
    private val ENVIRONMENTS: List<ResponseSigningEnvironment> = listOf(
        STAGING,
        environment("https://preview.ff-cdn.datad0g.com", "ff-cdn.datad0g.com"),
        environment("https://compute.ff-cdn.ap1.datadoghq.com", "ff-cdn.ap1.datadoghq.com"),
        environment("https://preview.ff-cdn.ap1.datadoghq.com", "ff-cdn.ap1.datadoghq.com"),
        environment("https://compute.ff-cdn.ap2.datadoghq.com", "ff-cdn.ap2.datadoghq.com"),
        environment("https://preview.ff-cdn.ap2.datadoghq.com", "ff-cdn.ap2.datadoghq.com"),
        environment("https://compute.ff-cdn.uk1.datadoghq.com", "ff-cdn.uk1.datadoghq.com"),
        environment("https://preview.ff-cdn.uk1.datadoghq.com", "ff-cdn.uk1.datadoghq.com"),
        environment("https://compute.ff-cdn.datadoghq.eu", "ff-cdn.datadoghq.eu"),
        environment("https://preview.ff-cdn.datadoghq.eu", "ff-cdn.datadoghq.eu"),
        environment("https://compute.ff-cdn.us5.datadoghq.com", "ff-cdn.us5.datadoghq.com"),
        environment("https://preview.ff-cdn.us5.datadoghq.com", "ff-cdn.us5.datadoghq.com"),
        environment("https://compute.ff-cdn.us3.datadoghq.com", "ff-cdn.us3.datadoghq.com"),
        environment("https://preview.ff-cdn.us3.datadoghq.com", "ff-cdn.us3.datadoghq.com"),
        environment("https://compute.ff-cdn.datadoghq.com", "ff-cdn.datadoghq.com"),
        environment("https://preview.ff-cdn.datadoghq.com", "ff-cdn.datadoghq.com")
    )

    private fun environment(origin: String, leafHost: String) = ResponseSigningEnvironment(origin, listOf(R1), leafHost)

    /** The request header that tells the server the signing profiles and the pinned roots of this build. */
    const val HEADER: String = "x-dd-feature-flags-signing"

    private const val PROFILE = "feature-flags-v1"

    private const val HTTPS_PORT = 443

    /**
     * The environment of the flags [endpoint] URL, by origin, or null: then signing is not available. Only an https
     * URL without userinfo has an environment.
     */
    fun environment(endpoint: String?): ResponseSigningEnvironment? {
        val url = endpoint?.toHttpUrlOrNull() ?: return null
        val signable = url.isHttps && url.username.isEmpty() && url.password.isEmpty()
        // One environment for each signing flags origin: 16 today. No per-request root work.
        val origin = if (signable) origin(url) else null
        return ENVIRONMENTS.firstOrNull { origin != null && it.origin == origin }
    }

    /**
     * The [HEADER] value for the flags [endpoint], or null if the endpoint has no environment. It is an RFC 9651
     * dictionary: `profiles` lists the profile tags, and `anchors` lists the [PinnedRoot.anchor] of each pinned root, in
     * pin order. The value is the same for every install of one build. It is not a covered signature component.
     */
    fun header(endpoint: String?): String? = environment(endpoint)?.let { header(it) }

    /** The [HEADER] value of [environment], or null if it has no root that parses. */
    fun header(environment: ResponseSigningEnvironment): String? {
        val roots = usableRoots(environment)
        if (roots.isEmpty()) return null
        return "profiles=(\"$PROFILE\"), anchors=(" + roots.joinToString(" ") { ":${it.anchor}:" } + ")"
    }

    /**
     * The roots of [environment] that parse, in pin order. The header and the chain verifier skip the same roots, so
     * the header never names a root that the verifier cannot use.
     */
    fun usableRoots(environment: ResponseSigningEnvironment): List<PinnedRoot> =
        environment.roots.filter { it.parse is CertificateParse.Parsed }

    /**
     * The origin of an https [url]: `https://`, the lowercase host (IPv6 in brackets) and the port if it is not 443.
     * Only an https URL has an environment, so this needs no other scheme.
     */
    fun origin(url: HttpUrl): String {
        val host = if (url.host.contains(':')) "[${url.host}]" else url.host
        return url.scheme + "://" + host + if (url.port == HTTPS_PORT) "" else ":${url.port}"
    }

    /** The [SigningBytes.anchor] of a padded base64 DER [root], or null if it is not a certificate of the profile. */
    internal fun anchor(root: String): String? {
        val der = root.decodeBase64()?.toByteArray() ?: return null
        val parse = SigningCertificateParser.tryParse(der, anchor = true)
        return (parse as? CertificateParse.Parsed)?.let { SigningBytes.anchor(it.certificate.spki) }
    }
}
