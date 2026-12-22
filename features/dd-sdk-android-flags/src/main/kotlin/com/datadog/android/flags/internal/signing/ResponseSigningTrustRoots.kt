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
     * `CN=Datadog Customer Signing Root CA - staging`, padded base64 DER (DER: the X.690 Distinguished Encoding Rules).
     * A root CA certificate is public data, not a secret: it holds no private key. The chain verifier pins it outside
     * the system trust store, so that verifyChain returns a leaf key only for a chain that ends at this root.
     * SHA-256 of the DER: `0e469f3cecc9cd51fd64373879636540512d56e99eecd70361c78b98c47ea934`.
     * Subject key identifier: `aa5e91e52cdb130d175eed1010a501c0ef45d60d`. Valid from 2026-11-19 to 2036-11-16.
     */
    const val STAGING_ROOT: String =
        "MIIB0TCCAXigAwIBAgIUeuKLTmp+6/G7at2Gdr8kEvQXr+MwCgYIKoZIzj0EAwIwNTEzMDEGA1UEAxMqRGF0YWRvZyBDdXN0b21l" +
            "ciBTaWduaW5nIFJvb3QgQ0EgLSBzdGFnaW5nMB4XDTI2MTExOTIzNTYzOVoXDTM2MTExNjIzNTcwOVowNTEzMDEGA1UEAxMqRGF0" +
            "YWRvZyBDdXN0b21lciBTaWduaW5nIFJvb3QgQ0EgLSBzdGFnaW5nMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEnqgqgmas0ot4" +
            "6nCUq418zkd+SCG5EzGmtxKAFSAT4rGTtmylNee/9Asw5nKeV5eLN5Ki7zZ/3wBgIBL/owvov6NmMGQwDgYDVR0PAQH/BAQDAgEG" +
            "MBIGA1UdEwEB/wQIMAYBAf8CAQIwHQYDVR0OBBYEFKpekeUs2xMNF17tEBClAcDvRdYNMB8GA1UdIwQYMBaAFKpekeUs2xMNF17t" +
            "EBClAcDvRdYNMAoGCCqGSM49BAMCA0cAMEQCIC6R3Cx6TgUbrKOr+jG2wvrbmNLt97tVUqEOne3nKrdtAiAXfSsjQefOVfiEFg+5" +
            "G3ksGZzZTkfOPxf0Zl1WOqmrgA=="

    /** The [SigningBytes.anchor] of [STAGING_ROOT], as the request header sends it. */
    const val STAGING_ROOT_ANCHOR: String = "3ujO5rUEw4vgI4KKr00NYc9q4ZJJszrtzCNUt9HQzQc="

    /**
     * The FFE staging flags server, which the SDK calls for [com.datadog.android.DatadogSite.STAGING]. [origin] is
     * the origin of `DatadogSite.STAGING.getFlagsEndpoint("compute")`; a unit test keeps the two equal. The origin is
     * a literal on purpose: a pin must not change when the endpoint code changes. Production has no entry yet.
     */
    val STAGING: ResponseSigningEnvironment = ResponseSigningEnvironment(
        origin = "https://compute.ff-cdn.datad0g.com",
        roots = listOf(PinnedRoot(STAGING_ROOT, STAGING_ROOT_ANCHOR)),
        leafHost = "ff-cdn.datad0g.com"
    )

    /** The request header that tells the server the signing profiles and the pinned roots of this build. */
    const val HEADER: String = "x-dd-feature-flags-signing"

    private const val PROFILE = "feature-flags-v1"

    private val ENVIRONMENTS = listOf(STAGING)

    private const val HTTPS_PORT = 443

    /**
     * The environment of the flags [endpoint] URL, by origin, or null: then signing is not available. Only an https
     * URL without userinfo has an environment.
     */
    fun environment(endpoint: String?): ResponseSigningEnvironment? {
        val url = endpoint?.toHttpUrlOrNull() ?: return null
        val signable = url.isHttps && url.username.isEmpty() && url.password.isEmpty()
        // One environment for each pinned flags origin: today one, at most a few. No per-request root work.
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
