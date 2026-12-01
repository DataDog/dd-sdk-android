/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import okhttp3.Headers
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.ByteString.Companion.toByteString
import java.math.BigInteger
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature

/**
 * Test-only signer of the RFC 9421 profile (response signing v1). It builds the signature base with its own code, as the
 * edge does, so it does not reuse SDK encoding. It covers the profile required set, then each request header of the
 * allowed set that the request has, then [minimumNotBefore] when it is set.
 */
internal object V1TestSigner {
    const val NONCE = "00112233445566778899aabbccddeeff"
    const val RESPONSE_CONTENT_TYPE = "application/json"
    private const val PREFIX = "x-datadog-feature-flags-"
    private const val TAG = "datadog.feature-flags.precomputed-assignments.v1"
    private val P256_N = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
    private val REQUIRED = listOf(
        "\"@status\"",
        "\"content-type\"",
        "\"${PREFIX}content-digest\"",
        "\"${PREFIX}signing-certificate\"",
        "\"${PREFIX}signing-chain\"",
        "\"@method\";req",
        "\"@authority\";req",
        "\"@path\";req",
        "\"@query\";req",
        "\"content-digest\";req",
        "\"dd-client-token\";req"
    )
    private val BOUND_REQUEST_HEADERS = listOf(
        "authorization",
        "content-type",
        "dd-application-id",
        "dd-assignment-token",
        "dd-service",
        "x-rkyv",
        "x-dd-feature-flags-capabilities"
    )

    /** The `Accept-Signature` value of the profile "Request" section. */
    fun acceptSignature(nonce: String = NONCE): String =
        "ffe=(${REQUIRED.joinToString(" ")});nonce=\"$nonce\";tag=\"$TAG\";alg=\"ecdsa-p256-sha256\""

    fun contentDigest(body: ByteArray): String = "sha-256=:${sha(body).toByteString().base64()}:"

    fun request(
        url: String = "https://preview.ff-cdn.datad0g.com/precompute-assignments",
        body: String = """{"data":{"type":"precompute-assignments-request"}}"""
    ): Request = Request.Builder().url(url)
        .header("dd-client-token", "fixture-token")
        .header("content-type", "application/vnd.api+json")
        .header("x-dd-feature-flags-capabilities", "assignment-encoding-flag-key-256-v1")
        .header("Accept-Signature", acceptSignature())
        .header("Content-Digest", contentDigest(body.toByteArray()))
        .post(body.toRequestBody())
        .build()

    /** The covered request headers: each one of the allowed set that [request] has, in profile order. */
    fun requestComponents(request: Request): List<String> =
        BOUND_REQUEST_HEADERS.filter { request.header(it) != null }.map { "\"$it\";req" }

    @Suppress("LongParameterList") // Each value is one field of the signed response.
    fun sign(
        key: PrivateKey,
        leaf: ByteArray,
        chain: List<ByteArray>,
        request: Request,
        body: ByteArray,
        created: Long,
        minimumNotBefore: Long? = null,
        extraResponseHeaders: List<Pair<String, String>> = emptyList(),
        extraComponents: List<String> = emptyList()
    ): Headers {
        val response = linkedMapOf(
            "content-type" to RESPONSE_CONTENT_TYPE,
            PREFIX + "content-digest" to contentDigest(body),
            PREFIX + "signing-certificate" to leaf.toByteString().base64(),
            PREFIX + "signing-chain" to chain.joinToString(",") { it.toByteString().base64() }
        )
        minimumNotBefore?.let { response[PREFIX + "minimum-leaf-not-before"] = it.toString() }
        extraResponseHeaders.forEach { (name, value) -> response[name] = value }
        val components = REQUIRED + requestComponents(request) +
            listOfNotNull(minimumNotBefore?.let { "\"${PREFIX}minimum-leaf-not-before\"" }) + extraComponents
        val nonce = Regex("nonce=\"([0-9a-f]{32})\"").find(request.header("Accept-Signature").orEmpty())
            ?.groupValues?.get(1) ?: NONCE
        val params = "(" + components.joinToString(" ") + ");created=$created;expires=${created + 300}" +
            ";nonce=\"$nonce\";keyid=\"${sha(leaf).toByteString().hex()}\";alg=\"ecdsa-p256-sha256\";tag=\"$TAG\""
        val base = components.map { component ->
            val name = component.substringAfter('"').substringBefore('"')
            val value = when (name) {
                "@status" -> "200"
                "@method" -> request.method
                "@authority" -> request.url.host + if (request.url.port == 443) "" else ":${request.url.port}"
                "@path" -> request.url.encodedPath
                "@query" -> "?" + (request.url.encodedQuery ?: "")
                else -> if (";req" in component) request.header(name) else response[name]
            }
            "$component: $value"
        } + "\"@signature-params\": $params"
        val der = Signature.getInstance("SHA256withECDSA").apply {
            initSign(key)
            update(base.joinToString("\n").toByteArray(Charsets.US_ASCII))
        }.sign()
        return Headers.Builder().apply {
            response.forEach { (name, value) -> add(name, value) }
            add("Signature-Input", "ffe=$params")
            add("Signature", "ffe=:${raw(der).toByteString().base64()}:")
        }.build()
    }

    fun requestBody(request: Request): ByteArray = Buffer().also { request.body?.writeTo(it) }.readByteArray()

    /** DER `SEQUENCE { INTEGER r, INTEGER s }` to raw low-s `r || s`. */
    private fun raw(der: ByteArray): ByteArray {
        val rLength = der[3].toInt()
        val r = BigInteger(der.copyOfRange(4, 4 + rLength))
        val s = BigInteger(der.copyOfRange(6 + rLength, der.size))
        return unsigned(r) + unsigned(if (s > P256_N.shiftRight(1)) P256_N - s else s)
    }

    private fun unsigned(value: BigInteger): ByteArray {
        val bytes = value.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return ByteArray(32 - bytes.size) + bytes
    }

    private fun sha(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}
