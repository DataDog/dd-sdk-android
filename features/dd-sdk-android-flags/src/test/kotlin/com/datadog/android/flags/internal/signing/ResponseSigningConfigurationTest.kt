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
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

internal class ResponseSigningConfigurationTest {
    @TestFactory
    fun `M allow signing on each signing site W environment() {site endpoint}`(): List<DynamicTest> =
        DatadogSite.values().map { site ->
            DynamicTest.dynamicTest(site.name) {
                // When
                val result = ResponseSigningConfiguration(ResponseSigningMode.REQUIRED).environment(site, null)
                // Then
                val host = SIGNING_SITES[site]
                assertThat(result?.origin).isEqualTo(host?.let { "https://compute.ff-cdn.$it" })
                assertThat(result?.leafHost).isEqualTo(host?.let { "ff-cdn.$it" })
            }
        } + DynamicTest.dynamicTest("unknown site") {
            assertThat(ResponseSigningConfiguration().environment(null, null)).isNull()
        }

    @TestFactory
    fun `M match the endpoint origin W environment() {custom endpoint on staging}`(): List<DynamicTest> = listOf(
        "https://compute.ff-cdn.datad0g.com/precompute-assignments" to "https://compute.ff-cdn.datad0g.com",
        "https://preview.ff-cdn.datad0g.com/precompute-assignments" to "https://preview.ff-cdn.datad0g.com",
        "https://PREVIEW.ff-cdn.datad0g.com:443/other/path?x=1" to "https://preview.ff-cdn.datad0g.com",
        "https://compute.ff-cdn.datadoghq.eu/precompute-assignments" to "https://compute.ff-cdn.datadoghq.eu",
        "https://ff-cdn.datad0g.com/precompute-assignments" to null,
        "https://preview.ff-cdn.datad0g.com:8443/precompute-assignments" to null,
        "http://preview.ff-cdn.datad0g.com/precompute-assignments" to null,
        "https://proxy.example.com/precompute-assignments" to null,
        "not a url" to null
    ).map { (endpoint, origin) ->
        DynamicTest.dynamicTest(endpoint) {
            // When
            val result = ResponseSigningConfiguration(ResponseSigningMode.REQUIRED)
                .environment(DatadogSite.STAGING, endpoint)
            // Then
            assertThat(result?.origin).isEqualTo(origin)
        }
    }

    @Test
    fun `M pin only the R1 root W environment() {staging configuration}`() {
        // When
        val environment = checkNotNull(
            ResponseSigningConfiguration(ResponseSigningMode.REQUIRED).environment(DatadogSite.STAGING, null)
        )
        // Then
        assertThat(environment.roots.map { it.certificate }).containsExactly(ResponseSigningTrustRoots.R1_ROOT)
        assertThat(environment.origin).isEqualTo("https://compute.ff-cdn.datad0g.com")
        assertThat(environment.leafHost).isEqualTo("ff-cdn.datad0g.com")
        val der = checkNotNull(environment.roots.single().certificate.decodeBase64())
        assertThat(der.sha256().hex()).isEqualTo(R1_ROOT_SHA256)
        assertThat(der.base64()).isEqualTo(environment.roots.single().certificate)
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
        assertThat(environment.roots.map { it.certificate }).hasSize(1).doesNotContain(
            ResponseSigningTrustRoots.R1_ROOT
        )
        assertThat(environment.origin).isNull()
        assertThat(environment.leafHost).isEqualTo(ResponseSigningTrustRoots.STAGING.leafHost)
        // A site without a signing endpoint has no environment, also with test roots.
        assertThat(configuration.environment(DatadogSite.US1_FED, null)).isNull()
    }

    private fun resource(name: String): JsonObject =
        JsonParser.parseString(resourceBytes("response-signing-v1/$name").toString(Charsets.UTF_8)).asJsonObject

    private fun resourceBytes(path: String): ByteArray = checkNotNull(javaClass.classLoader)
        .getResourceAsStream(path).let { checkNotNull(it) }.use { it.readBytes() }

    private companion object {
        val SIGNING_SITES = mapOf(
            DatadogSite.STAGING to "datad0g.com",
            DatadogSite.US1 to "datadoghq.com",
            DatadogSite.US3 to "us3.datadoghq.com",
            DatadogSite.US5 to "us5.datadoghq.com",
            DatadogSite.EU1 to "datadoghq.eu",
            DatadogSite.AP1 to "ap1.datadoghq.com",
            DatadogSite.AP2 to "ap2.datadoghq.com",
            DatadogSite.UK1 to "uk1.datadoghq.com"
        )
        const val R1_ROOT_SHA256 = "dd6943ca4f8395eb7ea2cccae04cab3274db9b4b5808d66ad89665ea2a04c681"
    }
}
