/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import com.datadog.android.DatadogSite
import com.datadog.android.flags.internal.getFlagsEndpoint
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsRequestFactory
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.function.ThrowingSupplier
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Duration

/**
 * The chain rules on chains that the test mints with the JDK, one profile change for each case. The shared
 * feature-flags-v1 corpus covers each rule as well (see [CertificateChainFeatureFlagsV1ConformanceTest]).
 */
@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CertificateChainVerifierTest {

    // region Certificate profile (minted chains)

    @TestFactory
    fun `M apply the certificate profile W verifyChain() {minted chains}`(): List<DynamicTest> = listOf(
        ProfileCase("control: two intermediates", null),
        ProfileCase("control: three intermediates", null, pathLengths = listOf(0, 1, 2), rootPathLength = 3),
        ProfileCase("control: one intermediate", null, pathLengths = listOf(0), rootPathLength = 1),
        ProfileCase("leaf EKU with sample OID and codeSigning", null, leafEku = listOf(SAMPLE_OID, CODE)),
        ProfileCase("leaf EKU contains serverAuth", null, leafEku = listOf(SERVER_AUTH, SAMPLE_OID, CODE)),
        ProfileCase("leaf EKU sample OID only", RULE_LEAF_EKU, leafEku = listOf(SAMPLE_OID)),
        ProfileCase("leaf EKU critical", null, leafEkuCritical = true),
        ProfileCase("leaf unknown extension with universal tag 0", null, leafExtra = "0000"),
        // libdd-rc accepts a redundant leading octet in an INTEGER that it does not read, and webpki rejects it in pathLen.
        ProfileCase("leaf unknown extension with a nonminimal INTEGER", null, leafExtra = "300402020001"),
        ProfileCase("leaf basicConstraints pathLen 0", null, leafBasic = "3003020100"),
        ProfileCase("leaf basicConstraints nonminimal pathLen 0", "certificate-encoding", leafBasic = "300402020000"),
        ProfileCase("leaf basicConstraints absent", null, leafBasic = null),
        ProfileCase("leaf basicConstraints not critical", null, leafBasicCritical = false),
        ProfileCase("leaf basicConstraints cA TRUE", "leaf-basic-constraints", leafBasic = "30030101ff"),
        ProfileCase("leaf SAN absent", "leaf-san", leafSan = null),
        ProfileCase("leaf SAN without the site host", "leaf-site-host", leafSan = listOf("other.datad0g.com")),
        ProfileCase("leaf SAN host in upper case", null, leafSan = listOf("FF-CDN.DATAD0G.COM")),
        ProfileCase("leaf EKU other product only", RULE_LEAF_EKU, leafEku = listOf(OTHER_PRODUCT)),
        ProfileCase("leaf EKU anyExtendedKeyUsage only", RULE_LEAF_EKU, leafEku = listOf(ANY)),
        ProfileCase("leaf EKU absent", null, leafEku = null),
        ProfileCase("leaf EKU empty", RULE_LEAF_EKU, leafEku = emptyList()),
        // libdd-rc does not check the keyUsage of the leaf.
        ProfileCase("leaf keyUsage nonminimal named bits", null, leafKeyUsage = "0303008000"),
        ProfileCase("leaf lifetime 72 h + 5 min + 1 s, now allowed", null, leafNotAfter = "260602000501Z"),
        ProfileCase("leaf lifetime 120 days + 5 min", null, leafNotAfter = "260927000500Z"),
        ProfileCase("leaf lifetime 120 days + 5 min + 1 s", "leaf-lifetime", leafNotAfter = "260927000501Z"),
        ProfileCase(
            "intermediate EKU with sample OID only",
            RULE_INTERMEDIATE_EKU,
            intermediateEku = listOf(SAMPLE_OID)
        ),
        ProfileCase(
            "intermediate EKU with sample OID and codeSigning",
            null,
            intermediateEku = listOf(SAMPLE_OID, CODE)
        ),
        ProfileCase("intermediate EKU anyExtendedKeyUsage only", RULE_INTERMEDIATE_EKU, intermediateEku = listOf(ANY)),
        ProfileCase("intermediate EKU serverAuth only", RULE_INTERMEDIATE_EKU, intermediateEku = listOf(SERVER_AUTH)),
        ProfileCase("intermediate pathLen above index", null, pathLengths = listOf(5, 7)),
        ProfileCase("intermediate pathLen 255 (two-byte INTEGER)", null, pathLengths = listOf(255, 255)),
        ProfileCase("intermediate pathLen 300 (above 255)", RULE_PATH_LENGTH, pathLengths = listOf(300, 300)),
        ProfileCase("intermediate 1 pathLen 0", RULE_PATH_LENGTH, pathLengths = listOf(0, 0)),
        ProfileCase(
            "intermediate 2 pathLen 1",
            RULE_PATH_LENGTH,
            pathLengths = listOf(0, 1, 1),
            rootPathLength = 3
        ),
        // libdd-rc accepts an intermediate without a path length.
        ProfileCase("intermediate pathLen absent", null, pathLengths = listOf(0, null)),
        ProfileCase(
            "intermediate basicConstraints not critical (libdd-rc accepts it)",
            null,
            intermediateBasicCritical = false
        ),
        ProfileCase(
            "intermediate keyUsage adds digitalSignature (libdd-rc does not check it)",
            null,
            intermediateKeyUsage = "03020186"
        ),
        ProfileCase("root pathLen equals intermediate count", null, rootPathLength = 2),
        ProfileCase("root pathLen absent", null, rootPathLength = null),
        // webpki does not check the basicConstraints or the EKU of a trust anchor.
        ProfileCase("root pathLen below intermediate count", null, rootPathLength = 1),
        ProfileCase("root EKU sample OID only", null, rootEku = listOf(SAMPLE_OID)),
        ProfileCase("root EKU with anyExtendedKeyUsage", null, rootEku = listOf(ANY)),
        ProfileCase("root EKU codeSigning only", null, rootEku = listOf(CODE)),
        ProfileCase("root EKU other product only", null, rootEku = listOf(OTHER_PRODUCT)),
        ProfileCase("four intermediates", null, pathLengths = listOf(0, 1, 2, 3), rootPathLength = 4),
        ProfileCase("six intermediates", null, pathLengths = listOf(0, 1, 2, 3, 4, 5), rootPathLength = 6),
        ProfileCase(
            "seven intermediates",
            "chain-count",
            pathLengths = listOf(0, 1, 2, 3, 4, 5, 6),
            rootPathLength = 7
        ),
        // webpki skips a malformed leaf SAN entry, except under a dNSName subtree.
        ProfileCase("leaf SAN entry with a space", null, leafSan = listOf(LEAF_HOST, "a b.datad0g.com")),
        ProfileCase(
            "leaf SAN entry with a space under a dNSName subtree",
            "leaf-san",
            leafSan = listOf(LEAF_HOST, "a b.datad0g.com"),
            nameConstraints = listOf("datad0g.com")
        ),
        ProfileCase("nameConstraints control", null, nameConstraints = listOf("datad0g.com")),
        ProfileCase(
            "nameConstraints underscore (a webpki DNS label can hold it)",
            null,
            nameConstraints = listOf("datad0g.com", "a_b.com")
        ),
        ProfileCase("nameConstraints empty label", "name-constraints", nameConstraints = listOf("datad0g.com", "a..b")),
        ProfileCase("nameConstraints trailing dot", "name-constraints", nameConstraints = listOf("datad0g.com.")),
        ProfileCase(
            "nameConstraints 254 characters",
            "name-constraints",
            nameConstraints = listOf("datad0g.com", "a".repeat(250) + ".com")
        ),
        ProfileCase("nameConstraints hyphen first", "name-constraints", nameConstraints = listOf("-datad0g.com")),
        ProfileCase(
            "nameConstraints 253 characters",
            null,
            nameConstraints = listOf(
                "datad0g.com",
                "${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(61)}"
            )
        ),
        // A leaf SAN entry can start with a `*` label; the permitted subtree still contains it.
        ProfileCase("leaf SAN wildcard", null, leafSan = listOf(LEAF_HOST, "*.datad0g.com")),
        ProfileCase("leaf SAN hyphen last", null, leafSan = listOf(LEAF_HOST, "a-.datad0g.com")),
        ProfileCase(
            "leaf SAN hyphen last under a dNSName subtree",
            "leaf-san",
            leafSan = listOf(LEAF_HOST, "a-.datad0g.com"),
            nameConstraints = listOf("datad0g.com")
        ),
        ProfileCase("leaf SAN 64-byte label", null, leafSan = listOf(LEAF_HOST, "a".repeat(64) + ".datad0g.com")),
        ProfileCase(
            "leaf SAN 64-byte label under a dNSName subtree",
            "leaf-san",
            leafSan = listOf(LEAF_HOST, "a".repeat(64) + ".datad0g.com"),
            nameConstraints = listOf("datad0g.com")
        ),
        // webpki reads a name with a last label of digits only as malformed.
        ProfileCase("leaf SAN numeric last label", null, leafSan = listOf(LEAF_HOST, "a.123")),
        ProfileCase(
            "leaf SAN numeric last label under a dNSName subtree",
            "leaf-san",
            leafSan = listOf(LEAF_HOST, "a.123"),
            nameConstraints = listOf("datad0g.com")
        ),
        ProfileCase("leaf SAN only a malformed name", "leaf-site-host", leafSan = listOf("a b.datad0g.com")),
        ProfileCase("leaf SAN 63-byte label", null, leafSan = listOf(LEAF_HOST, "a".repeat(63) + ".datad0g.com")),
        // An intermediate SAN is checked only against the nameConstraints of the CAs above it, as webpki does.
        ProfileCase("intermediate SAN", null, intermediateSan = listOf(LEAF_HOST)),
        ProfileCase(
            "intermediate SAN outside the root permitted subtree",
            RULE_NAME_CONSTRAINTS_PERMITTED,
            intermediateSan = listOf("other.example"),
            rootPermitted = listOf("datad0g.com")
        ),
        ProfileCase(
            "leaf SAN wildcard under an excluded subtree it covers",
            RULE_NAME_CONSTRAINTS_PERMITTED,
            leafSan = listOf(LEAF_HOST, "*.ff-cdn.datad0g.com"),
            excludedConstraints = listOf("preview.ff-cdn.datad0g.com")
        ),
        ProfileCase(
            "leaf SAN wildcard with one label under a dNSName subtree",
            "leaf-san",
            leafSan = listOf(LEAF_HOST, "*.com"),
            nameConstraints = listOf("com")
        ),
        ProfileCase(
            "excluded subtree equal to the host",
            RULE_NAME_CONSTRAINTS_PERMITTED,
            excludedConstraints = listOf(LEAF_HOST)
        ),
        ProfileCase(
            "excluded subtree of another host",
            null,
            excludedConstraints = listOf("preview.ff-cdn.datad0g.com")
        ),
        ProfileCase(
            "root nameConstraints exclude the host",
            RULE_NAME_CONSTRAINTS_PERMITTED,
            rootExcluded = listOf(LEAF_HOST)
        ),
        ProfileCase("root nameConstraints permit the host", null, rootPermitted = listOf("datad0g.com")),
        ProfileCase(
            "nameConstraints not critical, permit another host only",
            RULE_NAME_CONSTRAINTS_PERMITTED,
            nameConstraints = listOf("example.com"),
            nameConstraintsCritical = false
        ),
        ProfileCase("intermediate expired", RULE_CERTIFICATE_TIME, intermediateNotAfter = "260501000000Z"),
        ProfileCase("intermediate not yet valid", RULE_CERTIFICATE_TIME, intermediateNotBefore = "260701000000Z"),
        // webpki does not check the validity of a trust anchor.
        ProfileCase("pinned root expired", null, rootNotAfter = "260301000000Z"),
        ProfileCase("leaf policyMappings critical", "unsupported-constraint", leafPolicyMappingsCritical = true),
        ProfileCase("leaf policyMappings not critical", null, leafPolicyMappingsCritical = false),
        // DER leaves out the default FALSE, but webpki accepts it encoded.
        ProfileCase("leaf SAN with an explicit critical FALSE", null, leafSanExplicitFalse = true)
    ).map { case ->
        DynamicTest.dynamicTest(case.name) {
            // Given
            val chain = case.mint()

            // When
            val result = verify(chain)

            // Then
            assertThat((result as? ChainResult.Rejected)?.rule?.code).isEqualTo(case.expectedRule)
        }
    }

    @Test
    fun `M return the leaf key and the anchor W verifyChain() {valid chain}`() {
        // Given
        val chain = ProfileCase("control", null).mint()

        // When
        val result = verify(chain)

        // Then
        check(result is ChainResult.Verified) { "Expected a verified chain" }
        assertThat(result.leafPublicKey.encoded).isEqualTo(chain.leafKey.public.encoded)
        val rootKey = CertificateFactory.getInstance("X.509").generateCertificate(chain.root.inputStream()).publicKey
        assertThat(result.anchorId).isEqualTo(sha(rootKey.encoded).toByteString().base64())
    }

    @TestFactory
    fun `M apply the validity of every certificate W verifyChain() {proof window}`(): List<DynamicTest> = listOf(
        Triple("now at the leaf notBefore", LEAF_NOT_BEFORE, null),
        Triple("now before the leaf notBefore", LEAF_NOT_BEFORE - 1, RULE_CERTIFICATE_TIME),
        // RFC 5280 section 4.1.2.5: the validity includes notAfter.
        Triple("now at the leaf notAfter", LEAF_NOT_AFTER, null),
        Triple("now after the leaf notAfter", LEAF_NOT_AFTER + 1, RULE_CERTIFICATE_TIME)
    ).map { (name, now, rule) ->
        DynamicTest.dynamicTest(name) {
            // Given
            val chain = ProfileCase("control", null).mint()

            // When
            val result = verify(chain, now = now, created = now, expires = now)

            // Then
            assertThat((result as? ChainResult.Rejected)?.rule?.code).isEqualTo(rule)
        }
    } + listOf(
        Triple("created before the leaf notBefore", LEAF_NOT_BEFORE - 1, MINTED_NOW),
        Triple("expires after the leaf notAfter", MINTED_NOW, LEAF_NOT_AFTER + 1)
    ).map { (name, created, expires) ->
        DynamicTest.dynamicTest(name) {
            // Given
            val chain = ProfileCase("control", null).mint()

            // When
            val result = verify(chain, created = created, expires = expires)

            // Then
            check(result is ChainResult.Rejected) { "Expected a rejected chain" }
            assertThat(result.rule.code).isEqualTo(RULE_CERTIFICATE_TIME)
            assertThat(result.reason).isEqualTo(SigningFailureReason.EXPIRED_PROOF)
        }
    } + listOf(
        // now is inside every certificate; only the proof window leaves the intermediate validity.
        Triple(
            "created before the intermediate notBefore",
            ProfileCase("intermediate from 2026-05-31", null, intermediateNotBefore = "260531000000Z"),
            LEAF_NOT_BEFORE to MINTED_NOW
        ),
        Triple(
            "expires after the intermediate notAfter",
            ProfileCase("intermediate until 2026-06-01T00:01", null, intermediateNotAfter = "260601000100Z"),
            MINTED_NOW to MINTED_NOW + 2 * 60
        )
    ).map { (name, case, window) ->
        DynamicTest.dynamicTest(name) {
            // Given
            val chain = case.mint()

            // When
            val inside = verify(chain)
            val result = verify(chain, created = window.first, expires = window.second)

            // Then
            assertThat(inside).isInstanceOf(ChainResult.Verified::class.java)
            assertThat((result as? ChainResult.Rejected)?.rule?.code).isEqualTo(RULE_CERTIFICATE_TIME)
        }
    }

    // endregion

    // region Pinned roots

    @Test
    fun `M accept W verifyChain() {chain under the second pinned root}`() {
        // Given
        val chain = ProfileCase("control", null).mint()
        val other = ProfileCase("other root", null).mint()

        // When
        val result = verify(chain, roots = listOf(other.root, chain.root))

        // Then
        assertThat(result).isInstanceOf(ChainResult.Verified::class.java)
    }

    @Test
    fun `M accept W verifyChain() {root issued the leaf, header with an unrelated certificate}`() {
        // Given
        val direct = ProfileCase("root issues the leaf", null, pathLengths = emptyList()).mint()
        val unrelated = ProfileCase("unrelated chain", null).mint().intermediates.first()
        val chain = direct.copy(intermediates = listOf(unrelated))

        // When
        val result = verify(chain)

        // Then
        check(result is ChainResult.Verified) { "Expected a verified chain" }
        assertThat(result.leafPublicKey.encoded).isEqualTo(chain.leafKey.public.encoded)
    }

    @Test
    fun `M report the issuing root failure W verifyChain() {chain expired under the second root}`() {
        // Given
        val chain = ProfileCase("control", null).mint()
        val other = ProfileCase("other root", null).mint()

        // When
        val result = verify(chain, roots = listOf(other.root, chain.root), now = LEAF_NOT_AFTER + 1)

        // Then
        assertThat((result as? ChainResult.Rejected)?.rule?.code).isEqualTo(RULE_CERTIFICATE_TIME)
    }

    @Test
    fun `M reject with key-identifier W verifyChain() {chain under an unrelated root}`() {
        // Given
        val chain = ProfileCase("control", null).mint()
        val other = ProfileCase("other root", null).mint()

        // When
        val result = verify(chain, roots = listOf(other.root))

        // Then
        check(result is ChainResult.Rejected) { "Expected a rejected chain" }
        assertThat(result.rule).isEqualTo(SigningRule.KEY_IDENTIFIER)
        assertThat(result.reason).isEqualTo(SigningFailureReason.INVALID_CERTIFICATE)
    }

    @Test
    fun `M reject with missing-anchor W verifyChain() {no pinned root}`() {
        // Given
        val chain = ProfileCase("control", null).mint()

        // When
        val result = verify(chain, roots = emptyList())

        // Then
        check(result is ChainResult.Rejected) { "Expected a rejected chain" }
        assertThat(result.rule).isEqualTo(SigningRule.MISSING_ANCHOR)
        assertThat(result.reason).isEqualTo(SigningFailureReason.MISSING_ANCHOR)
    }

    @TestFactory
    fun `M report invalid-proof W verifyChain() {proof structure rules}`(): List<DynamicTest> {
        val chain = ProfileCase("control", null).mint()
        return listOf(
            "chain-count" to verify(chain.copy(intermediates = emptyList())),
            "certificate-size" to verify(chain.copy(leaf = ByteArray(4097)))
        ).map { (rule, result) ->
            DynamicTest.dynamicTest(rule) {
                // Then
                check(result is ChainResult.Rejected) { "Expected a rejected chain" }
                assertThat(result.rule.code).isEqualTo(rule)
                assertThat(result.reason).isEqualTo(SigningFailureReason.INVALID_PROOF)
            }
        }
    }

    @Test
    fun `M reject with chain-count W verifyChain() {intermediate AKI is its own SKI}`() {
        // Given
        val loopKey = keyPair()
        val loopName = der(0x30, der(0x31, der(0x30, der(6, "550403".hex()), der(12, "Loop".toByteArray()))))
        val self = Minted(ByteArray(0), loopName, loopKey, sha(loopKey.public.encoded).copyOf(20))
        val loop = Minted.mint("Loop", loopKey, self, caExtensions(255, true, "03020106", null))
        val leafKey = keyPair()
        val leaf = Minted.mint(
            "ffe-signer",
            leafKey,
            loop,
            listOf(
                extension(KEY_USAGE, true, "03020780".hex()),
                extension(SUBJECT_ALT_NAME, false, san(listOf(LEAF_HOST)))
            ),
            "260530000000Z",
            "260602000000Z"
        )
        val chain = MintedChain(ProfileCase("root", null).mint().root, listOf(loop.der), leaf.der, leafKey)

        // When
        val result = assertTimeoutPreemptively(Duration.ofSeconds(10), ThrowingSupplier { verify(chain) })

        // Then
        assertThat((result as? ChainResult.Rejected)?.rule).isEqualTo(SigningRule.CHAIN_COUNT)
    }

    @Test
    fun `M reject with certificate-time W verifyChain() {now before the leaf notBefore, proof window inside}`() {
        // Given
        val chain = ProfileCase("control", null).mint()

        // When
        val result = verify(chain, now = LEAF_NOT_BEFORE - 1, created = MINTED_NOW, expires = MINTED_NOW)

        // Then
        assertThat((result as? ChainResult.Rejected)?.rule).isEqualTo(SigningRule.CERTIFICATE_TIME)
    }

    @Test
    fun `M reject with chain-root W verifyChain() {intermediate issuer name is not the root subject}`() {
        // Given
        val root = Minted.mint("Root", keyPair(), null, caExtensions(1, true, "03020106", null))
        val otherName = der(0x30, der(0x31, der(0x30, der(6, "550403".hex()), der(12, "Other".toByteArray()))))
        val intermediate = Minted.mint(
            "Intermediate 0",
            keyPair(),
            Minted(root.der, otherName, root.keyPair, root.keyId),
            caExtensions(0, true, "03020106", null)
        )
        val leafKey = keyPair()
        val leaf = Minted.mint(
            "ffe-signer",
            leafKey,
            intermediate,
            listOf(
                extension(KEY_USAGE, true, "03020780".hex()),
                extension(SUBJECT_ALT_NAME, false, san(listOf(LEAF_HOST)))
            ),
            "260530000000Z",
            "260602000000Z"
        )

        // When
        val result = verify(MintedChain(root.der, listOf(intermediate.der), leaf.der, leafKey))

        // Then
        assertThat((result as? ChainResult.Rejected)?.rule).isEqualTo(SigningRule.CHAIN_ROOT)
    }

    @Test
    fun `M list every anchor in pin order W header() {two roots}`() {
        // Given
        val roots = listOf(ProfileCase("first", null).mint().root, ProfileCase("second", null).mint().root)
            .map { testRoot(it.toByteString().base64()) }
        val environment = ResponseSigningEnvironment(null, roots, LEAF_HOST)

        // When
        val header = ResponseSigningTrustRoots.header(environment)

        // Then
        assertThat(header).isEqualTo(
            "profiles=(\"feature-flags-v1\"), anchors=(:${roots[0].anchor}: :${roots[1].anchor}:)"
        )
    }

    @Test
    fun `M skip a root that does not parse W header() and verifyChain() {same roots}`() {
        // Given
        val chain = ProfileCase("control", null).mint()
        val good = testRoot(chain.root.toByteString().base64())
        val environment = ResponseSigningEnvironment(null, listOf(PinnedRoot("AAAA", "AAAA"), good), LEAF_HOST)

        // When
        val header = ResponseSigningTrustRoots.header(environment)
        val result = CertificateChainVerifier(TEST_PROVIDER).verifyChain(
            chain.leaf,
            chain.intermediates,
            environment,
            MINTED_NOW,
            MINTED_NOW,
            MINTED_NOW
        )

        // Then
        assertThat(header).isEqualTo("profiles=(\"feature-flags-v1\"), anchors=(:${good.anchor}:)")
        assertThat((result as? ChainResult.Verified)?.anchorId).isEqualTo(good.anchor)
    }

    // endregion

    // region Endpoint table

    @TestFactory
    fun `M match the endpoint origin W environment()`(forge: Forge): List<DynamicTest> {
        // The scheme, port and userinfo define the behavior; the host casing, path and query do not.
        val host = forge.aCasing(STAGING_HOST)
        val path = forge.anEndpointPath()
        return listOf(
            "https://$host$path" to true,
            "https://$host:443$path" to true,
            "https://${forge.aCasing("ff-cdn.datad0g.com")}$path" to false,
            "https://$host:8443$path" to false,
            "http://$host$path" to false,
            "https://${forge.aCasing("compute.ff-cdn.ddog-gov.com")}$path" to false,
            "https://proxy.example.com$path" to false,
            "https://user@$host$path" to false,
            "https://:secret@$host$path" to false,
            "blob:https://$host$path" to false,
            "not a url" to false
        ).map { (endpoint, expected) -> environmentTest(endpoint, expected) }
    }

    private fun environmentTest(endpoint: String, expected: Boolean): DynamicTest =
        DynamicTest.dynamicTest(endpoint) {
            // When
            val result = ResponseSigningTrustRoots.environment(endpoint)

            // Then
            assertThat(result).isSameAs(ResponseSigningTrustRoots.STAGING.takeIf { expected })
        }

    @Test
    fun `M reject with unsupported-site W verifyChain() {endpoint without an entry}`(forge: Forge) {
        // Given
        val chain = ProfileCase("control", null).mint()

        // When
        val result = CertificateChainVerifier(TEST_PROVIDER).verifyChain(
            chain.leaf,
            chain.intermediates,
            "https://$PROXY_HOST${forge.anEndpointPath()}",
            MINTED_NOW,
            MINTED_NOW,
            MINTED_NOW
        )

        // Then
        check(result is ChainResult.Rejected) { "Expected a rejected chain" }
        assertThat(result.rule).isEqualTo(SigningRule.UNSUPPORTED_SITE)
        assertThat(result.reason).isEqualTo(SigningFailureReason.UNSUPPORTED_SITE)
    }

    @Test
    fun `M reject a chain under a test root W verifyChain() {staging endpoint}`(forge: Forge) {
        // Given
        val chain = ProfileCase("control", null).mint()

        // When
        val result = CertificateChainVerifier(TEST_PROVIDER).verifyChain(
            chain.leaf,
            chain.intermediates,
            "https://$STAGING_HOST${forge.anEndpointPath()}",
            MINTED_NOW,
            MINTED_NOW,
            MINTED_NOW
        )

        // Then
        assertThat((result as? ChainResult.Rejected)?.rule).isEqualTo(SigningRule.KEY_IDENTIFIER)
    }

    @Test
    fun `M give the profile and the pinned root anchors W header() {staging endpoint}`(forge: Forge) {
        // When
        val result = ResponseSigningTrustRoots.header("https://$STAGING_HOST${forge.anEndpointPath()}")

        // Then
        assertThat(ResponseSigningTrustRoots.HEADER).isEqualTo("x-dd-feature-flags-signing")
        assertThat(
            result
        ).isEqualTo("profiles=(\"feature-flags-v1\"), anchors=(:3ujO5rUEw4vgI4KKr00NYc9q4ZJJszrtzCNUt9HQzQc=:)")
    }

    @Test
    fun `M pin the default staging flags origin W STAGING {DatadogSite STAGING with the SDK domain}`() {
        // Given
        // The SDK constant, not a literal: the test fails when the default endpoint moves away from the pin.
        val domain = PrecomputedAssignmentsRequestFactory.COMPUTE_CUSTOMER_DOMAIN
        val endpoint = checkNotNull(DatadogSite.STAGING.getFlagsEndpoint(domain)).toHttpUrl()

        // When
        val environment = ResponseSigningTrustRoots.environment(endpoint.toString())

        // Then
        assertThat(ResponseSigningTrustRoots.STAGING.origin).isEqualTo(ResponseSigningTrustRoots.origin(endpoint))
        assertThat(environment).isSameAs(ResponseSigningTrustRoots.STAGING)
    }

    @Test
    fun `M match the precomputed anchor W anchor() {staging root}`() {
        // When
        val anchor = ResponseSigningTrustRoots.anchor(ResponseSigningTrustRoots.STAGING_ROOT)

        // Then
        assertThat(anchor).isEqualTo(ResponseSigningTrustRoots.STAGING_ROOT_ANCHOR)
        assertThat(ResponseSigningTrustRoots.STAGING.roots.single().anchor)
            .isEqualTo(ResponseSigningTrustRoots.STAGING_ROOT_ANCHOR)
    }

    @Test
    fun `M parse the root once W parse {repeated reads}`() {
        // Given
        val root = ResponseSigningTrustRoots.STAGING.roots.single()

        // When
        val first = root.parse
        val second = root.parse

        // Then
        assertThat(first).isInstanceOf(CertificateParse.Parsed::class.java)
        assertThat(second).isSameAs(first)
    }

    @Test
    fun `M return null W header() {endpoint without an entry}`(forge: Forge) {
        // When
        val result = ResponseSigningTrustRoots.header("https://$PROXY_HOST${forge.anEndpointPath()}")

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M pin only the staging root W STAGING`() {
        // Given
        val environment = ResponseSigningTrustRoots.STAGING
        val der = checkNotNull(environment.roots.single().certificate.decodeBase64())

        // When
        val root = CertificateFactory.getInstance("X.509")
            .generateCertificate(der.toByteArray().inputStream()) as X509Certificate

        // Then
        assertThat(environment.roots.map { it.certificate }).containsExactly(ResponseSigningTrustRoots.STAGING_ROOT)
        assertThat(environment.origin).isEqualTo("https://compute.ff-cdn.datad0g.com")
        assertThat(environment.leafHost).isEqualTo("ff-cdn.datad0g.com")
        assertThat(der.sha256().hex()).isEqualTo(STAGING_ROOT_SHA256)
        assertThat(der.base64()).isEqualTo(ResponseSigningTrustRoots.STAGING_ROOT)
        assertThat(root.subjectX500Principal.name).isEqualTo("CN=Datadog Customer Signing Root CA - staging")
        assertThat(root.basicConstraints).isEqualTo(2)
    }

    // endregion

    // region DER and time

    @TestFactory
    fun `M reject constructed universal types other than SEQUENCE and SET W SigningDer read()`(): List<DynamicTest> =
        listOf("300424020400", "300430022400", "3004a0022c00").map { value ->
            DynamicTest.dynamicTest(value) {
                // When / Then
                assertThatThrownBy { SigningDer.read(SigningBytes.fromHex(value)) }
                    .isInstanceOf(SigningCheckException::class.java)
            }
        } + DynamicTest.dynamicTest("SEQUENCE and SET stay accepted") {
            // When / Then
            assertThat(SigningDer.read(SigningBytes.fromHex("3005310302010a")).children).hasSize(1)
        } + DynamicTest.dynamicTest("universal tag 0 stays accepted") {
            // When / Then
            assertThat(SigningDer.read(SigningBytes.fromHex("30020000")).children.single().tag).isEqualTo(0)
        }

    @TestFactory
    fun `M decode certificate validity W SigningDer read() {time value}`(): List<DynamicTest> = listOf(
        Triple(23, "700101000000Z", 0L),
        Triple(23, "490101000000Z", 2493072000L),
        Triple(24, "20500101000000Z", 2524608000L)
    ).map { (tag, value, expected) ->
        DynamicTest.dynamicTest(value) {
            // Given
            val der = byteArrayOf(tag.toByte(), value.length.toByte()) + value.toByteArray(Charsets.US_ASCII)

            // When
            val actual = SigningDer.read(der).time

            // Then
            assertThat(actual).isEqualTo(expected)
        }
    }

    @TestFactory
    fun `M reject invalid certificate validity W SigningDer read() {time value}`(): List<DynamicTest> = listOf(
        24 to "20260229000000Z",
        24 to "20261301000000Z",
        24 to "20260101240000Z",
        24 to "20260101000060Z",
        24 to "00000101000000Z",
        24 to "15000229000000Z",
        24 to "19691231235959Z",
        23 to "501231235959Z"
    ).map { (tag, value) ->
        DynamicTest.dynamicTest(value) {
            // Given
            val der = byteArrayOf(tag.toByte(), value.length.toByte()) + value.toByteArray(Charsets.US_ASCII)

            // When / Then
            assertThatThrownBy { SigningDer.read(der) }.isInstanceOf(SigningCheckException::class.java)
        }
    }

    // endregion

    // region helpers

    /** [value] with a random letter case: hosts match without case. */
    private fun Forge.aCasing(value: String): String =
        value.map { if (aBool()) it.uppercaseChar() else it }.joinToString("")

    /** A path with an optional query: only the origin selects the environment. */
    private fun Forge.anEndpointPath(): String = aStringMatching("/[a-z]+(/[a-z]+)?(\\?[a-z]+=[a-z0-9]+)?")

    private fun verify(
        chain: MintedChain,
        roots: List<ByteArray> = listOf(chain.root),
        now: Long = MINTED_NOW,
        created: Long = now,
        expires: Long = now
    ): ChainResult = CertificateChainVerifier(TEST_PROVIDER).verifyChain(
        leaf = chain.leaf,
        intermediates = chain.intermediates,
        environment = ResponseSigningEnvironment(null, roots.map { testRoot(it.toByteString().base64()) }, LEAF_HOST),
        now = now,
        created = created,
        expires = expires
    )

    private data class MintedChain(
        val root: ByteArray,
        val intermediates: List<ByteArray>,
        val leaf: ByteArray,
        val leafKey: KeyPair
    )

    private data class ProfileCase(
        val name: String,
        val expectedRule: String?,
        val pathLengths: List<Int?> = listOf(0, 1),
        val rootPathLength: Int? = 2,
        val leafEku: List<String>? = listOf(CODE),
        val leafEkuCritical: Boolean = false,
        val leafBasic: String? = "3000",
        val leafBasicCritical: Boolean = true,
        val leafSan: List<String>? = listOf(LEAF_HOST),
        val intermediateEku: List<String>? = null,
        val intermediateBasicCritical: Boolean = true,
        val intermediateKeyUsage: String = "03020106",
        val rootEku: List<String>? = null,
        val leafKeyUsage: String = "03020780",
        val leafNotAfter: String = "260602000000Z",
        val nameConstraints: List<String>? = null,
        val excludedConstraints: List<String>? = null,
        val nameConstraintsCritical: Boolean = true,
        val rootPermitted: List<String>? = null,
        val rootExcluded: List<String>? = null,
        val rootNotAfter: String = "270101000000Z",
        val intermediateNotBefore: String = "260101000000Z",
        val intermediateNotAfter: String = "270101000000Z",
        val intermediateSan: List<String>? = null,
        val leafSanExplicitFalse: Boolean = false,
        val leafExtra: String? = null,
        val leafPolicyMappingsCritical: Boolean? = null
    ) {
        fun mint(): MintedChain {
            val root = Minted.mint(
                "Root",
                keyPair(),
                null,
                caExtensions(rootPathLength, true, "03020106", rootEku) +
                    listOfNotNull(nameConstraints(rootPermitted, rootExcluded, critical = true)),
                notAfter = rootNotAfter
            )
            // Mint from the root down; the list order is the reverse (index 0 issued the leaf).
            var issuer = root
            val intermediates = pathLengths.indices.reversed().map { index ->
                Minted.mint(
                    "Intermediate $index",
                    keyPair(),
                    issuer,
                    caExtensions(pathLengths[index], intermediateBasicCritical, intermediateKeyUsage, intermediateEku) +
                        listOfNotNull(
                            nameConstraints(nameConstraints, excludedConstraints, nameConstraintsCritical)
                                ?.takeIf { index == 0 },
                            intermediateSan?.takeIf { index == 0 }?.let { extension(SUBJECT_ALT_NAME, false, san(it)) }
                        ),
                    notBefore = if (index == 0) intermediateNotBefore else "260101000000Z",
                    notAfter = if (index == 0) intermediateNotAfter else "270101000000Z"
                ).also { issuer = it }
            }.reversed()
            val leafKey = keyPair()
            val leafExtensions = listOfNotNull(
                leafBasic?.let { extension(BASIC_CONSTRAINTS, leafBasicCritical, it.hex()) },
                extension(KEY_USAGE, true, leafKeyUsage.hex()),
                leafEku?.let { extension(EKU, leafEkuCritical, eku(it)) },
                leafSan?.let {
                    if (leafSanExplicitFalse) {
                        der(0x30, der(6, SUBJECT_ALT_NAME.hex()), "010100".hex(), der(4, san(it)))
                    } else {
                        extension(SUBJECT_ALT_NAME, false, san(it))
                    }
                },
                leafExtra?.let { extension(OTHER_PRODUCT, false, it.hex()) },
                // policyMappings: SEQUENCE OF SEQUENCE { issuerDomainPolicy, subjectDomainPolicy }.
                leafPolicyMappingsCritical?.let {
                    extension(POLICY_MAPPINGS, it, der(0x30, der(0x30, der(6, "2a03".hex()), der(6, "2a04".hex()))))
                }
            )
            val leaf = Minted.mint("ffe-signer", leafKey, issuer, leafExtensions, "260530000000Z", leafNotAfter)
            return MintedChain(root.der, intermediates.map { it.der }, leaf.der, leafKey)
        }

        // A nameConstraints extension with dNSName subtrees: permitted [0], then excluded [1].
        private fun nameConstraints(permitted: List<String>?, excluded: List<String>?, critical: Boolean): ByteArray? {
            if (permitted == null && excluded == null) return null
            fun subtrees(tag: Int, names: List<String>) =
                der(tag, *names.map { der(0x30, der(0x82, it.toByteArray())) }.toTypedArray())
            val fields = listOfNotNull(permitted?.let { subtrees(0xa0, it) }, excluded?.let { subtrees(0xa1, it) })
            return extension(NAME_CONSTRAINTS, critical, der(0x30, *fields.toTypedArray()))
        }
    }

    private class Minted(val der: ByteArray, val name: ByteArray, val keyPair: KeyPair, val keyId: ByteArray) {
        companion object {
            @Suppress("LongParameterList") // The fields of one test certificate.
            fun mint(
                subject: String,
                keyPair: KeyPair,
                issuer: Minted?,
                extensions: List<ByteArray>,
                notBefore: String = "260101000000Z",
                notAfter: String = "270101000000Z"
            ): Minted {
                val name = der(0x30, der(0x31, der(0x30, der(6, "550403".hex()), der(12, subject.toByteArray()))))
                val keyId = sha(keyPair.public.encoded).copyOf(20)
                val signer = issuer ?: Minted(ByteArray(0), name, keyPair, keyId)
                val all = extensions + listOf(
                    extension(SUBJECT_KEY_ID, false, der(4, keyId)),
                    // A self-signed root names its own SKI as its AKI, as R1 does; libdd-rc requires both.
                    extension(AUTHORITY_KEY_ID, false, der(0x30, der(0x80, signer.keyId)))
                )
                val tbs = der(
                    0x30,
                    "a003020102".hex(),
                    der(2, byteArrayOf(0x01) + sha(keyPair.public.encoded).copyOf(8)),
                    ECDSA_SHA256,
                    signer.name,
                    der(0x30, der(23, notBefore.toByteArray()), der(23, notAfter.toByteArray())),
                    name,
                    keyPair.public.encoded,
                    der(0xa3, der(0x30, *all.toTypedArray()))
                )
                val signature = Signature.getInstance(SigningAlgorithm.SIGNATURE).apply {
                    initSign(signer.keyPair.private)
                    update(tbs)
                }.sign()
                return Minted(der(0x30, tbs, ECDSA_SHA256, der(3, byteArrayOf(0) + signature)), name, keyPair, keyId)
            }
        }
    }

    private companion object {
        // 2026-06-01T00:00:00Z, inside the leaf validity 2026-05-30T00:00:00Z to 2026-06-02T00:00:00Z.
        const val MINTED_NOW = 1780272000L
        const val LEAF_NOT_BEFORE = 1780099200L
        const val LEAF_NOT_AFTER = 1780358400L
        const val STAGING_ROOT_SHA256 = "0e469f3cecc9cd51fd64373879636540512d56e99eecd70361c78b98c47ea934"
        const val STAGING_HOST = "compute.ff-cdn.datad0g.com"
        const val PROXY_HOST = "flags-proxy.example.com"

        const val RULE_LEAF_EKU = "leaf-eku"
        const val RULE_INTERMEDIATE_EKU = "intermediate-eku"
        const val RULE_PATH_LENGTH = "intermediate-path-length"
        const val RULE_CERTIFICATE_TIME = "certificate-time"
        const val RULE_NAME_CONSTRAINTS_PERMITTED = "name-constraints-permitted"

        const val BASIC_CONSTRAINTS = "551d13"
        const val KEY_USAGE = "551d0f"
        const val EKU = "551d25"
        const val SUBJECT_KEY_ID = "551d0e"
        const val AUTHORITY_KEY_ID = "551d23"
        const val SUBJECT_ALT_NAME = "551d11"
        const val NAME_CONSTRAINTS = "551d1e"
        const val POLICY_MAPPINGS = "551d21"
        const val LEAF_HOST = "ff-cdn.datad0g.com"
        const val SAMPLE_OID = "2b06010401868d1f0101"
        const val OTHER_PRODUCT = "2b06010401868d1f0102"
        const val ANY = "551d2500"
        const val CODE = "2b06010505070303"
        const val SERVER_AUTH = "2b06010505070301"
        val ECDSA_SHA256 = "300a06082a8648ce3d040302".hex()

        fun caExtensions(pathLength: Int?, critical: Boolean, keyUsage: String, eku: List<String>?): List<ByteArray> {
            val basic = der(
                0x30,
                "0101ff".hex(),
                *listOfNotNull(pathLength?.let { der(2, BigInteger.valueOf(it.toLong()).toByteArray()) })
                    .toTypedArray()
            )
            return listOfNotNull(
                extension(BASIC_CONSTRAINTS, critical, basic),
                extension(KEY_USAGE, true, keyUsage.hex()),
                eku?.let { extension(EKU, false, eku(it)) }
            )
        }

        fun san(names: List<String>): ByteArray = der(0x30, *names.map { der(0x82, it.toByteArray()) }.toTypedArray())

        fun eku(oids: List<String>): ByteArray = der(0x30, *oids.map { der(6, it.hex()) }.toTypedArray())

        fun extension(oid: String, critical: Boolean, value: ByteArray): ByteArray = der(
            0x30,
            der(6, oid.hex()),
            *(if (critical) arrayOf("0101ff".hex()) else emptyArray()),
            der(4, value)
        )

        fun der(tag: Int, vararg contents: ByteArray): ByteArray {
            val value = contents.fold(ByteArray(0)) { acc, part -> acc + part }
            val length = when {
                value.size < 128 -> byteArrayOf(value.size.toByte())
                value.size < 256 -> byteArrayOf(0x81.toByte(), value.size.toByte())
                else -> byteArrayOf(0x82.toByte(), (value.size shr 8).toByte(), value.size.toByte())
            }
            return byteArrayOf(tag.toByte()) + length + value
        }

        fun keyPair(): KeyPair = KeyPairGenerator.getInstance(SigningAlgorithm.KEY).apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

        fun sha(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

        fun String.hex(): ByteArray = decodeHex().toByteArray()
    }

    // endregion
}
