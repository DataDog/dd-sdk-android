/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.internal.signing.rfc9421.ResponseResult
import com.datadog.android.flags.internal.signing.rfc9421.ResponseSigningV1
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okio.ByteString.Companion.decodeBase64
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * The feature-flags-v1 chain-only cases (ffe-system-test-data `response-signing/rc-detached/feature-flags-v1/`),
 * fetched at the pin in `ci/feature-flags-precomputed-fixtures.json`. Each case must give the corpus verdict, the
 * corpus rule code and the SDK reason of that rule code, as the feature-flags-v1 README defines it.
 *
 * The leaf signature rules (`signature-*`) run after the chain, on the response signature, so they are not part of
 * [CertificateChainVerifier]. For a case that fails only one of them, the chain must verify. A case with a
 * `leaf_signature` (the Wycheproof group) then runs [ResponseSigningV1.verifyLeafSignature] with the leaf key of the
 * chain, and must give the corpus `signature-*` rule code.
 */
internal class CertificateChainFeatureFlagsV1ConformanceTest {

    @TestFactory
    fun `M match the corpus rule code and reason W verifyChain() {feature-flags-v1 cases}`(): List<DynamicTest> {
        val groups = groups()
        val cases = groups.flatMap { group ->
            group.getAsJsonArray("cases").map { group["group"].asString + "/" + it.asJsonObject["name"].asString to it }
        }
        assertThat(cases).hasSize(CASE_COUNT)
        assertThat(cases.count { (_, it) -> expected(it.asJsonObject)["verdict"].asString == "accept" })
            .isEqualTo(ACCEPT_COUNT)
        return cases.map { (id, element) ->
            DynamicTest.dynamicTest(id) {
                // Given
                val case = element.asJsonObject
                val want = expected(case)
                val wantRule = want["rule_code"].takeUnless { it.isJsonNull }?.asString
                    ?.takeUnless { it.startsWith(SIGNATURE_RULE_PREFIX) }

                // When
                val result = verify(case)

                // Then
                assertThat((result as? ChainResult.Rejected)?.rule?.code).describedAs(id).isEqualTo(wantRule)
                assertThat((result as? ChainResult.Rejected)?.reason?.code).describedAs(id)
                    .isEqualTo(wantRule?.let { sdkReason(it) })
                case.getAsJsonObject("leaf_signature")?.let { signature ->
                    val leafKey = (result as ChainResult.Verified).leafPublicKey
                    val signatureResult = ResponseSigningV1(TEST_PROVIDER.name).verifyLeafSignature(
                        leafPublicKey = leafKey,
                        message = bytes(signature["message_b64"].asString),
                        signature = bytes(signature["signature_b64"].asString)
                    )
                    assertThat((signatureResult as? ResponseResult.Rejected)?.rule).describedAs(id)
                        .isEqualTo(want["rule_code"].takeUnless { it.isJsonNull }?.asString)
                }
            }
        }
    }

    private fun expected(case: JsonObject): JsonObject = case.getAsJsonObject("expected").getAsJsonObject(PROFILE)

    private fun sdkReason(rule: String): String = when (rule) {
        "chain-count", "certificate-size" -> "invalid-proof"
        "certificate-time" -> "expired-proof"
        else -> "invalid-certificate"
    }

    private fun verify(case: JsonObject): ChainResult = CertificateChainVerifier(TEST_PROVIDER).verifyChain(
        leaf = bytes(case["leaf_b64"].asString),
        intermediates = case.getAsJsonArray("intermediates_b64").map { bytes(it.asString) },
        environment = ResponseSigningEnvironment(
            origin = null,
            roots = listOf(testRoot(case["root_b64"].asString)),
            leafHost = "ff-cdn." + case["site"].asString
        ),
        now = case["now"].asLong,
        created = case["created"].asLong,
        expires = case["expires"].asLong
    )

    private fun groups(): List<JsonObject> {
        val index = json("SOURCE.json")
        val names = index.getAsJsonObject("files").keySet().filter { it.endsWith(".json") }.sorted()
        assertThat(names).hasSize(GROUP_COUNT)
        val groups = names.map { json(it) }
        groups.forEach { assertThat(it["profile"].asString).describedAs(it["group"].asString).isEqualTo(PROFILE) }
        return groups
    }

    private fun json(name: String): JsonObject {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("$FOLDER/$name")) { "Missing $name" }
        return JsonParser.parseString(stream.use { it.readBytes() }.toString(Charsets.UTF_8)).asJsonObject
    }

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    private companion object {
        const val FOLDER = "response-signing-feature-flags-v1"
        const val GROUP_COUNT = 10
        const val CASE_COUNT = 805
        const val ACCEPT_COUNT = 306
        const val PROFILE = "feature-flags-v1"
        const val SIGNATURE_RULE_PREFIX = "signature-"
    }
}
