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
 * [ResponseSigningTrustRoots.origin]), its pinned [roots] (padded base64 DER) and the [leafHost] that one leaf SAN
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

    private const val HTTPS_PORT = 443
    private const val HTTP_PORT = 80

    /**
     * The environment of the flags [endpoint] URL, by origin, or null: then signing is not available. Only an https
     * URL without userinfo has an environment.
     */
    fun environment(endpoint: String?): ResponseSigningEnvironment? {
        val url = endpoint?.toHttpUrlOrNull() ?: return null
        val signable = url.isHttps && url.username.isEmpty() && url.password.isEmpty()
        return ENVIRONMENTS.firstOrNull { signable && it.origin == origin(url) }
    }

    /** The scheme, `://`, the lowercase host (IPv6 in brackets) and the port if it is not the default port. */
    fun origin(url: HttpUrl): String {
        val host = if (url.host.contains(':')) "[${url.host}]" else url.host
        val defaultPort = if (url.isHttps) HTTPS_PORT else HTTP_PORT
        return url.scheme + "://" + host + if (url.port == defaultPort) "" else ":${url.port}"
    }
}
