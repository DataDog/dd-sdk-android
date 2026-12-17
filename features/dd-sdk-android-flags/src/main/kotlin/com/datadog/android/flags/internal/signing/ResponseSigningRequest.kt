/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.internal.signing.rfc9421.ResponseSigningV1
import com.datadog.android.flags.internal.signing.rfc9421.SfBareItem
import com.datadog.android.flags.internal.signing.rfc9421.SfMember
import com.datadog.android.flags.internal.signing.rfc9421.SigningCheckException
import com.datadog.android.flags.internal.signing.rfc9421.StructuredFields
import com.datadog.android.flags.internal.signing.rfc9421.v1Check
import com.datadog.android.flags.internal.signing.rfc9421.v1Failure
import okhttp3.Request
import okio.Buffer
import okio.ByteString.Companion.toByteString
import java.io.IOException

/**
 * The signed precompute request of response signing v1: the SDK adds `Accept-Signature`, `Content-Digest` and the
 * [ResponseSigningTrustRoots.HEADER] hint to its own request. [ResponseSigningV1.checkResponse] checks the request
 * again (corpus step 1) before it reads a response.
 */
internal object ResponseSigningRequest {

    /** `Accept-Signature` with the full required set, then `nonce`, `tag` and `alg`, as the profile shows it. */
    @Suppress("UnsafeThirdPartyFunctionCall") // listOf only builds a list.
    fun acceptSignature(nonce: String): String = ResponseSigningV1.LABEL + "=" + StructuredFields.serialize(
        SfMember.InnerList(
            ResponseSigningV1.REQUIRED.map { component ->
                SfMember.Item(
                    SfBareItem.Text(component.name),
                    if (component.request) listOf(REQ to SfBareItem.Bool(true)) else emptyList()
                )
            },
            listOf(
                PARAMETER_NONCE to SfBareItem.Text(nonce),
                PARAMETER_TAG to SfBareItem.Text(ResponseSigningV1.TAG),
                PARAMETER_ALG to SfBareItem.Text(ResponseSigningV1.ALG)
            )
        )
    )

    /**
     * [original] with `Accept-Signature` and a `Content-Digest` over the exact body bytes that it sends. A non-null
     * [signingHeader] is the [ResponseSigningTrustRoots.HEADER] value. It is not a covered component.
     *
     * @throws SigningCheckException with [ResponseSigningV1.REQUEST_SHAPE] if the SDK cannot sign this request.
     */
    @Suppress("UnsafeThirdPartyFunctionCall") // toByteString copies a range that is inside the array.
    fun prepare(original: Request, nonce: String, signingHeader: String? = null): Request {
        val url = original.url
        v1Check(
            original.method == "POST" && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                url.fragment == null,
            ResponseSigningV1.REQUEST_SHAPE
        )
        val body = requestBody(original)
        v1Check(body.size <= ResponseSigningV1.MAX_REQUEST_BYTES, ResponseSigningV1.REQUEST_SHAPE)
        val digest = body.toByteString().sha256().base64()

        // The caller handles IllegalStateException as an unsupported request.
        @Suppress("UnsafeThirdPartyFunctionCall")
        val builder = original.newBuilder()
            .header("Accept-Signature", acceptSignature(nonce))
            .header("Content-Digest", "sha-256=:$digest:")
        // The caller handles IllegalArgumentException as an unsupported request.
        @Suppress("UnsafeThirdPartyFunctionCall")
        signingHeader?.let { builder.header(ResponseSigningTrustRoots.HEADER, it) }
        @Suppress("UnsafeThirdPartyFunctionCall")
        return builder.build()
    }

    /** The transport sent the same method, URL, body and signed headers as the SDK's own copy. */
    fun matchesRequest(expected: Request, actual: Request): Boolean = try {
        expected.method == actual.method && expected.url == actual.url &&
            requestBody(expected).contentEquals(requestBody(actual)) &&
            (REQUEST_HEADERS + ResponseSigningV1.ACCEPT_SIGNATURE_HEADER).all {
                expected.headers.values(it) == actual.headers.values(it)
            }
    } catch (_: SigningCheckException) {
        false
    }

    private fun requestBody(request: Request): ByteArray {
        val body = Buffer()
        try {
            request.body?.writeTo(body)
        } catch (_: IOException) {
            v1Failure(ResponseSigningV1.REQUEST_SHAPE)
        }
        return body.signingBytes()
    }

    private const val REQ = "req"
    private const val PARAMETER_NONCE = "nonce"
    private const val PARAMETER_TAG = "tag"
    private const val PARAMETER_ALG = "alg"

    // The request headers that a signature can cover (profile rule 2), in profile order. A transport that changes one
    // of them changes the signed request.
    private val REQUEST_HEADERS = listOf(
        ResponseSigningV1.CONTENT_DIGEST_HEADER,
        "dd-client-token",
        "authorization",
        "content-type",
        "dd-application-id",
        "dd-assignment-token",
        "dd-service",
        "x-rkyv",
        "x-dd-feature-flags-capabilities"
    )
}

/** The bytes of this buffer; a read failure is a [rule] failure. */
internal fun Buffer.signingBytes(rule: String = ResponseSigningV1.REQUEST_SHAPE): ByteArray = try {
    readByteArray()
} catch (_: IOException) {
    v1Failure(rule)
}
