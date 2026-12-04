/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * One signing environment: the flags endpoint [origin] (`https://` + authority, see
 * [ResponseSigningVerifier.authority]), its pinned [roots] (padded base64 DER) and the [leafHost] that one leaf SAN
 * dNSName must equal. A null [origin] admits any origin; only test roots use it.
 */
internal data class ResponseSigningEnvironment(
    val origin: String?,
    val roots: List<String>,
    val leafHost: String
)

/** The pinned trust anchors, per endpoint. Responses never supply or replace them. */
internal object ResponseSigningTrustRoots {

    /**
     * `CN=Datadog Customer Signing Root CA - staging`, padded base64 DER.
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

    /** The staging flags endpoint. Production has no entry yet. */
    val STAGING: ResponseSigningEnvironment = ResponseSigningEnvironment(
        origin = "https://preview.ff-cdn.datad0g.com",
        roots = listOf(STAGING_ROOT),
        leafHost = "ff-cdn.datad0g.com"
    )

    private val ENVIRONMENTS = listOf(STAGING)

    /** The request header of [signingHeaderValue]. */
    const val SIGNING_HEADER: String = "x-dd-feature-flags-signing"
    private const val PROFILES = "profiles"
    private const val ANCHORS = "anchors"
    private val PROFILE_TAGS = listOf("ffe-v1")
    private const val PIN_BYTES = 32

    // The TBSCertificate fields: version, serial, signature, issuer, validity, subject, then SubjectPublicKeyInfo.
    private const val SPKI_INDEX = 6

    /** The environment of the flags [endpoint] URL, by origin, or null: then signing is not available. */
    fun environment(endpoint: String?): ResponseSigningEnvironment? {
        val url = endpoint?.toHttpUrlOrNull() ?: return null
        return ENVIRONMENTS.firstOrNull { it.origin == origin(url) }
    }

    fun origin(url: HttpUrl): String = url.scheme + "://" + ResponseSigningVerifier.authority(url)

    /**
     * The `x-dd-feature-flags-signing` request header value: an RFC 9651 dictionary with the profile tags that the
     * client can verify and the [anchorPin] of each pinned root, in pin order. It is the same for every install of one
     * build. It is a hint only and not a covered component: the client verifies against its own pins.
     */
    fun signingHeaderValue(roots: List<String>): String =
        "$PROFILES=" + StructuredFields.serialize(
            SfMember.InnerList(PROFILE_TAGS.map { SfMember.Item(SfBareItem.Text(it), emptyList()) }, emptyList())
        ) + ", $ANCHORS=" + StructuredFields.serialize(
            SfMember.InnerList(
                roots.mapNotNull { anchorPin(it) }.map { pin ->
                    SfMember.Item(SfBareItem.Bytes(ResponseSigningVerifier.base64(pin, PIN_BYTES)), emptyList())
                },
                emptyList()
            )
        )

    /**
     * The HPKP `pin-sha256` form of a pinned [root] (padded base64 DER): the base64 SHA-256 of its DER
     * SubjectPublicKeyInfo. Null for a root that does not parse; such a root never verifies a chain.
     */
    fun anchorPin(root: String): String? = try {
        val der = ResponseSigningVerifier.base64(root, 2 * ResponseSigningVerifier.MAX_CERTIFICATE_BYTES)
        SigningDer.read(der).sequence().firstOrNull()?.sequence()?.getOrNull(SPKI_INDEX)?.let { spkiPin(it.encoded) }
    } catch (_: IllegalArgumentException) {
        null
    }

    /** The base64 SHA-256 of a DER SubjectPublicKeyInfo. */
    fun spkiPin(spki: ByteArray): String = spki.signingBytes().sha256().base64()
}
