/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import com.google.gson.JsonParser
import okio.ByteString.Companion.decodeBase64
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * The chains that the staging and production edges serve (leaf, A1, S1; public certificates only), from
 * openfeature-js-client `packages/browser/test/transport/responseSigning/chain/`. Each chain ends at R1. The A1 name
 * constraints and the leaf SAN bind each chain to its own DC.
 */
internal class ResponseSigningRealChainTest {

    @TestFactory
    fun `M verify each chain for its own endpoints W verifyChain() {before the leaf notAfter}`(): List<DynamicTest> =
        CHAINS.flatMap { chain ->
            listOf("compute", "preview").map { prefix ->
                DynamicTest.dynamicTest("${chain.name} on $prefix") {
                    // Given
                    val endpoint = endpoint(prefix, chain.site)
                    val now = chain.leafNotBefore + ONE_HOUR_SECONDS

                    // When
                    val result = verify(chain, endpoint, now)

                    // Then
                    assertThat(result).describedAs(chain.name).isInstanceOf(ChainResult.Verified::class.java)
                    assertThat((result as ChainResult.Verified).anchorId)
                        .isEqualTo(ResponseSigningTrustRoots.R1_ROOT_ANCHOR)
                }
            }
        }

    @TestFactory
    fun `M fail with expired-proof W verifyChain() {after the leaf notAfter}`(): List<DynamicTest> =
        CHAINS.map { chain ->
            DynamicTest.dynamicTest(chain.name) {
                // When
                val result = verify(chain, endpoint("compute", chain.site), chain.leafNotAfter + 1)

                // Then
                check(result is ChainResult.Rejected) { "Expected a rejected chain for ${chain.name}" }
                assertThat(result.rule).isEqualTo(SigningRule.CERTIFICATE_TIME)
                assertThat(result.reason).isEqualTo(SigningFailureReason.EXPIRED_PROOF)
            }
        }

    @TestFactory
    fun `M reject W verifyChain() {chain of another DC}`(): List<DynamicTest> =
        CHAINS.map { chain ->
            val other = CHAINS[(CHAINS.indexOf(chain) + 1) % CHAINS.size]
            DynamicTest.dynamicTest("${chain.name} on ${other.site}") {
                // When
                val result = verify(chain, endpoint("compute", other.site), chain.leafNotBefore + ONE_HOUR_SECONDS)

                // Then
                check(result is ChainResult.Rejected) { "Expected a rejected chain for ${chain.name}" }
                assertThat(result.reason).isEqualTo(SigningFailureReason.INVALID_CERTIFICATE)
                assertThat(result.rule).isIn(SigningRule.NAME_CONSTRAINTS_PERMITTED, SigningRule.LEAF_SITE_HOST)
            }
        }

    @Test
    fun `M pin one root W environment() {every signing endpoint}`() {
        // When
        val environments = CHAINS.flatMap { chain ->
            listOf("compute", "preview").map { ResponseSigningTrustRoots.environment(endpoint(it, chain.site)) }
        }

        // Then
        assertThat(environments).hasSize(SIGNING_ENDPOINTS).doesNotContainNull()
        environments.forEach { environment ->
            assertThat(checkNotNull(environment).roots.map { it.anchor })
                .containsExactly(ResponseSigningTrustRoots.R1_ROOT_ANCHOR)
        }
    }

    private fun verify(chain: RealChain, endpoint: String, now: Long): ChainResult =
        CertificateChainVerifier(TEST_PROVIDER).verifyChain(
            leaf = chain.leaf,
            intermediates = chain.intermediates,
            endpoint = endpoint,
            now = now,
            created = now,
            expires = now
        )

    private class RealChain(val name: String, val site: String) {
        private val json = JsonParser.parseString(
            checkNotNull(javaClass.getResource("/response-signing-real-chains/$name-chain.json")).readText()
        ).asJsonObject

        val leaf: ByteArray = bytes(json["leaf_b64"].asString)
        val intermediates: List<ByteArray> = json.getAsJsonArray("intermediates_b64").map { bytes(it.asString) }
        private val parsedLeaf = SigningCertificateParser.parse(leaf)
        val leafNotBefore: Long = parsedLeaf.notBefore
        val leafNotAfter: Long = parsedLeaf.notAfter
    }

    private companion object {
        const val ONE_HOUR_SECONDS = 3600L
        const val SIGNING_ENDPOINTS = 16

        val CHAINS = listOf(
            RealChain("staging-us1", "datad0g.com"),
            RealChain("prod-ap1", "ap1.datadoghq.com"),
            RealChain("prod-ap2", "ap2.datadoghq.com"),
            RealChain("prod-uk1", "uk1.datadoghq.com"),
            RealChain("prod-eu1", "datadoghq.eu"),
            RealChain("prod-us5", "us5.datadoghq.com"),
            RealChain("prod-us3", "us3.datadoghq.com"),
            RealChain("prod-us1", "datadoghq.com")
        )

        fun endpoint(prefix: String, site: String): String = "https://$prefix.ff-cdn.$site/precompute-assignments"

        fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()
    }
}
