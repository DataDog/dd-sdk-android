/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration

import com.datadog.android.flags.integration.tests.utils.httpResponse
import com.google.gson.JsonParser
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Signs RFC 9421 profile responses with the test CA fixture key, as the edge does, independently of the SDK verifier.
 */
internal object CanonicalResponseSigner {
    private const val PREFIX = "x-datadog-feature-flags-"
    const val DEFAULT_CREDENTIAL = "two-intermediates"
    private const val CONTENT_TYPE_HEADER = "content-type"
    private const val CONTENT_TYPE = "application/json"
    private const val SELECTION_IGNORED_HEADER = "dd-flag-selection-ignored"
    private val P256_N = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
    private val BOUND_REQUEST_HEADERS = listOf(
        "authorization",
        "content-type",
        "dd-application-id",
        "dd-assignment-token",
        "dd-service",
        "x-rkyv",
        "x-dd-feature-flags-capabilities"
    )

    /** Another generation under the same test root, with a different leaf and lower intermediate. */
    const val ROTATED_CREDENTIAL = "rotated-lower-intermediate"

    private fun credential(name: String) = JsonParser.parseString(
        checkNotNull(javaClass.getResource("/response-signing-chain/$name.json")).readText()
    ).asJsonObject

    // The shared chain manifest fixes the clock at which every chain credential is valid.
    val now = JsonParser.parseString(
        checkNotNull(javaClass.getResource("/response-signing-chain/manifest.json")).readText()
    ).asJsonObject["now"].asLong
    val root = checkNotNull(javaClass.getResource("/response-signing-chain/root-a.pem")).readText()
        .lines().filter { it.isNotBlank() && !it.startsWith("-----") }.joinToString("")

    /**
     * [minimumNotBefore] adds the covered revocation header. [flagSelectionIgnored] sets the covered
     * `dd-flag-selection-ignored` value, and [listSelectionIgnored] false sends that header without covering it.
     */
    fun response(
        request: Request,
        body: String,
        credentialName: String = DEFAULT_CREDENTIAL,
        issuedAt: Long = now,
        minimumNotBefore: Long? = null,
        flagSelectionIgnored: String? = null,
        listSelectionIgnored: Boolean = true
    ): Response = httpResponse(request, body = body).newBuilder()
        .headers(
            signedHeaders(
                request,
                body.toByteArray(Charsets.UTF_8),
                credentialName,
                issuedAt,
                minimumNotBefore,
                flagSelectionIgnored,
                listSelectionIgnored
            )
        )
        .build()

    fun notBefore(credentialName: String): Long = (
        CertificateFactory.getInstance("X.509")
            .generateCertificate(bytes(leafCertificate(credentialName)).inputStream()) as X509Certificate
        ).notBefore.time / 1000

    fun leafCertificate(credentialName: String): String =
        credential(credentialName)["certificate_der_base64"].asString

    @Suppress("LongMethod") // One signature base, built in the edge order.
    private fun signedHeaders(
        request: Request,
        body: ByteArray,
        credentialName: String,
        issuedAt: Long,
        minimumNotBefore: Long?,
        flagSelectionIgnored: String?,
        listSelectionIgnored: Boolean
    ): Headers {
        val accept = request.header("accept-signature") ?: return Headers.Builder().build()
        val credential = credential(credentialName)
        val leaf = credential["certificate_der_base64"].asString
        val response = linkedMapOf(
            CONTENT_TYPE_HEADER to CONTENT_TYPE,
            PREFIX + "content-digest" to digest(body),
            PREFIX + "signing-certificate" to leaf,
            PREFIX + "signing-chain" to credential.getAsJsonArray("intermediates_der_base64").joinToString(",") {
                it.asString
            }
        )
        minimumNotBefore?.let { response[PREFIX + "minimum-leaf-not-before"] = it.toString() }
        flagSelectionIgnored?.let { response[SELECTION_IGNORED_HEADER] = it }
        // The edge covers the Accept-Signature list, each received request header of the allowed set, then the
        // headers that it acts on.
        val required = Regex("feature-flags=\\(([^)]*)\\)").find(accept)?.groupValues?.get(1).orEmpty().split(' ')
        val components = required + BOUND_REQUEST_HEADERS.filter { request.header(it) != null }.map { "\"$it\";req" } +
            listOfNotNull(
                minimumNotBefore?.let { "\"${PREFIX}minimum-leaf-not-before\"" },
                flagSelectionIgnored?.takeIf { listSelectionIgnored }?.let { "\"$SELECTION_IGNORED_HEADER\"" }
            )
        val nonce = checkNotNull(Regex("nonce=\"([0-9a-f]{32})\"").find(accept)).groupValues[1]
        val params = "(" + components.joinToString(" ") + ");created=$issuedAt;expires=${issuedAt + 300}" +
            ";nonce=\"$nonce\";keyid=\"${sha(bytes(leaf)).toByteString().hex()}\";alg=\"ecdsa-p256-sha256\"" +
            ";tag=\"datadog.feature-flags.precomputed-assignments.v1\""
        val url = request.url
        val base = components.map { component ->
            val name = component.substringAfter('"').substringBefore('"')
            val value = when (name) {
                "@status" -> "200"
                "@method" -> request.method
                "@authority" -> url.host + if (url.port == 443) "" else ":${url.port}"
                "@path" -> url.encodedPath
                "@query" -> "?" + (url.encodedQuery ?: "")
                else -> if (";req" in component) request.header(name) else response[name]
            }
            "$component: $value"
        } + "\"@signature-params\": $params"
        val key = KeyFactory.getInstance("EC")
            .generatePrivate(PKCS8EncodedKeySpec(bytes(credential["private_key_pkcs8_der_base64"].asString)))
        val der = Signature.getInstance("SHA256withECDSA").apply {
            initSign(key)
            update(base.joinToString("\n").toByteArray(Charsets.US_ASCII))
        }.sign()
        return Headers.Builder()
            .apply { response.forEach { (name, value) -> add(name, value) } }
            .add("signature-input", "feature-flags=$params")
            .add("signature", "feature-flags=:${raw(der).toByteString().base64()}:")
            .build()
    }

    private fun digest(body: ByteArray): String = "sha-256=:${sha(body).toByteString().base64()}:"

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

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()
    private fun sha(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}
