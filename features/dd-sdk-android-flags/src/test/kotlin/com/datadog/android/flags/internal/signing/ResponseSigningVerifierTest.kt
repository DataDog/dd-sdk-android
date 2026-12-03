/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.DatadogSite
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningMode
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okio.ByteString.Companion.decodeBase64
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

internal class ResponseSigningVerifierTest {
    @TestFactory
    fun `M allow signing only on the staging endpoint W environment() {site endpoint}`(): List<DynamicTest> =
        DatadogSite.values().map { site ->
            DynamicTest.dynamicTest(site.name) {
                // When
                val result = ResponseSigningConfiguration(ResponseSigningMode.REQUIRED).environment(site, null)
                // Then
                assertThat(result).isEqualTo(ResponseSigningTrustRoots.STAGING.takeIf { site == DatadogSite.STAGING })
            }
        } + DynamicTest.dynamicTest("unknown site") {
            assertThat(ResponseSigningConfiguration().environment(null, null)).isNull()
        }

    @TestFactory
    fun `M match the endpoint origin W environment() {custom endpoint on staging}`(): List<DynamicTest> = listOf(
        "https://preview.ff-cdn.datad0g.com/precompute-assignments" to true,
        "https://PREVIEW.ff-cdn.datad0g.com:443/other/path?x=1" to true,
        "https://ff-cdn.datad0g.com/precompute-assignments" to false,
        "https://preview.ff-cdn.datad0g.com:8443/precompute-assignments" to false,
        "http://preview.ff-cdn.datad0g.com/precompute-assignments" to false,
        "https://proxy.example.com/precompute-assignments" to false,
        "not a url" to false
    ).map { (endpoint, expected) ->
        DynamicTest.dynamicTest(endpoint) {
            // When
            val result = ResponseSigningConfiguration(ResponseSigningMode.REQUIRED)
                .environment(DatadogSite.STAGING, endpoint)
            // Then
            assertThat(result).isEqualTo(ResponseSigningTrustRoots.STAGING.takeIf { expected })
        }
    }

    @Test
    fun `M pin only the staging root W environment() {production configuration}`() {
        // When
        val environment = checkNotNull(
            ResponseSigningConfiguration(ResponseSigningMode.REQUIRED).environment(DatadogSite.STAGING, null)
        )
        // Then
        assertThat(environment.roots).containsExactly(ResponseSigningTrustRoots.STAGING_ROOT)
        assertThat(environment.origin).isEqualTo("https://preview.ff-cdn.datad0g.com")
        assertThat(environment.leafHost).isEqualTo("ff-cdn.datad0g.com")
        val der = checkNotNull(environment.roots.single().decodeBase64())
        assertThat(der.sha256().hex()).isEqualTo(STAGING_ROOT_SHA256)
        assertThat(der.base64()).isEqualTo(environment.roots.single())
    }

    @Test
    fun `M issue the staging DC intermediate W STAGING_ROOT`() {
        // Given
        val factory = CertificateFactory.getInstance("X.509")
        val root = factory.generateCertificate(
            checkNotNull(ResponseSigningTrustRoots.STAGING_ROOT.decodeBase64()).toByteArray().inputStream()
        ) as X509Certificate
        val intermediate = factory.generateCertificate(
            checkNotNull(javaClass.getResourceAsStream("/response-signing-chain/staging-us1-dc-intermediate.pem"))
        ) as X509Certificate
        // When
        intermediate.verify(root.publicKey)
        // Then
        assertThat(intermediate.issuerX500Principal).isEqualTo(root.subjectX500Principal)
        assertThat(root.subjectX500Principal.name).isEqualTo("CN=Datadog Customer Signing Root CA - staging")
        assertThat(root.basicConstraints).isEqualTo(2)
    }

    @Test
    fun `M keep test roots out of production W environment() {test override}`() {
        // Given
        val roots = mutableListOf(resource("corpus.json")["anchor_der_base64"].asString)
        val configuration = ResponseSigningConfiguration(ResponseSigningMode.REQUIRED, roots.toList())
        // When
        val environment = configuration.environment(DatadogSite.STAGING, "http://localhost:8080/flags")
        roots.clear()
        // Then
        checkNotNull(environment)
        assertThat(environment.roots).hasSize(1).doesNotContain(ResponseSigningTrustRoots.STAGING_ROOT)
        assertThat(environment.origin).isNull()
        assertThat(environment.leafHost).isEqualTo(ResponseSigningTrustRoots.STAGING.leafHost)
        assertThat(configuration.environment(DatadogSite.US1, null)).isNull()
    }

    @TestFactory
    fun `M decode certificate validity W signingTime()`(): List<DynamicTest> = listOf(
        Triple(23, "500101000000Z", -631152000L),
        Triple(23, "700101000000Z", 0L),
        Triple(23, "490101000000Z", 2493072000L),
        Triple(24, "20500101000000Z", 2524608000L)
    ).map { (tag, value, expected) ->
        DynamicTest.dynamicTest(value) {
            // Given
            val der = byteArrayOf(tag.toByte(), value.length.toByte()) + value.toByteArray(Charsets.US_ASCII)
            // When
            val actual = signingTime(SigningDer.read(der))
            // Then
            assertThat(actual).isEqualTo(expected)
        }
    }

    @TestFactory
    fun `M reject invalid certificate validity W signingTime()`(): List<DynamicTest> = listOf(
        "20260229000000Z",
        "20261301000000Z",
        "20260101240000Z",
        "20260101000060Z",
        "00000101000000Z"
    ).map { value ->
        DynamicTest.dynamicTest(value) {
            // Given
            val der = byteArrayOf(24, value.length.toByte()) + value.toByteArray(Charsets.US_ASCII)
            // When + Then
            assertThatThrownBy { signingTime(SigningDer.read(der)) }.isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    private fun resource(name: String): JsonObject =
        JsonParser.parseString(resourceBytes("response-signing-v1/$name").toString(Charsets.UTF_8)).asJsonObject

    private fun resourceBytes(path: String): ByteArray = checkNotNull(javaClass.classLoader)
        .getResourceAsStream(path).let { checkNotNull(it) }.use { it.readBytes() }

    private companion object {
        const val STAGING_ROOT_SHA256 = "0e469f3cecc9cd51fd64373879636540512d56e99eecd70361c78b98c47ea934"
    }
}
