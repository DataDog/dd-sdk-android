/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.decodeHex
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.math.BigInteger
import java.security.Key
import java.security.KeyFactory
import java.security.KeyFactorySpi
import java.security.PrivateKey
import java.security.Provider
import java.security.PublicKey
import java.security.Security
import java.security.SignatureSpi
import java.security.spec.KeySpec
import java.util.Random

/**
 * Hardening of the chain parser: the pinned crypto provider, the signature value range, and malformed or mutated
 * certificates. The inputs come from the first accepted feature-flags-v1 `v1-rules` case.
 */
internal class CertificateChainHardeningTest {

    @AfterEach
    fun `tear down`() {
        Security.removeProvider(AcceptAllProvider.NAME)
    }

    // region crypto provider

    @Test
    fun `M fail closed W verifyChain() {provider without P-256 ECDSA}`() {
        // When
        val result = verify(CertificateChainVerifier(EmptyProvider()), base.leaf, base.chain)

        // Then
        check(result is ChainResult.Rejected) { "Expected a rejected chain" }
        assertThat(result.reason).isEqualTo(SigningFailureReason.UNAVAILABLE_CRYPTO)
        assertThat(result.rule).isEqualTo(SigningRule.CRYPTO_PROVIDER)
    }

    @Test
    fun `M ignore a provider at position 1 W verifyChain() {provider accepts every signature}`() {
        // Given
        // The one global registration in this class: a provider at position 1 must not be used.
        Security.insertProviderAt(AcceptAllProvider(), 1)
        val tampered = withSignature(base.leaf, BigInteger.ONE, BigInteger.ONE)

        // When
        val valid = verify(CertificateChainVerifier(TEST_PROVIDER), base.leaf, base.chain)
        val rejected = verify(CertificateChainVerifier(TEST_PROVIDER), tampered, base.chain)

        // Then
        assertThat(valid).isInstanceOf(ChainResult.Verified::class.java)
        assertThat((rejected as? ChainResult.Rejected)?.rule).isEqualTo(SigningRule.CHAIN_LINK)
    }

    // endregion

    // region signature value range

    @Test
    fun `M reject W verifyChain() {certificate signature r = 2^256 - 1}`() {
        // Given
        val maximum = BigInteger.ONE.shiftLeft(256) - BigInteger.ONE
        val leaf = withSignature(base.leaf, maximum, BigInteger.ONE)
        val intermediate = withSignature(base.chain[0], maximum, BigInteger.ONE)

        // When
        val leafResult = verify(CertificateChainVerifier(TEST_PROVIDER), leaf, base.chain)
        val intermediateResult = verify(CertificateChainVerifier(TEST_PROVIDER), base.leaf, listOf(intermediate))

        // Then
        assertThat((leafResult as? ChainResult.Rejected)?.rule).isEqualTo(SigningRule.CHAIN_LINK)
        assertThat((intermediateResult as? ChainResult.Rejected)?.rule).isEqualTo(SigningRule.CHAIN_ROOT)
    }

    @Test
    fun `M reject W verifyChain() {certificate signature r = n, provider accepts every signature}`() {
        // Given
        val verifier = CertificateChainVerifier(AcceptAllProvider())
        val leafAtOrder = withSignature(base.leaf, P256_ORDER, BigInteger.ONE)
        val leafBelowOrder = withSignature(base.leaf, P256_ORDER - BigInteger.ONE, BigInteger.ONE)

        // When
        val rejected = verify(verifier, leafAtOrder, base.chain)
        val accepted = verify(verifier, leafBelowOrder, base.chain)

        // Then
        assertThat((rejected as? ChainResult.Rejected)?.rule).isEqualTo(SigningRule.CHAIN_LINK)
        assertThat(accepted).isInstanceOf(ChainResult.Verified::class.java)
    }

    @Test
    fun `M propagate a programming error W verifyChain() {provider throws IllegalStateException}`() {
        // When / Then
        assertThatThrownBy { verify(CertificateChainVerifier(BrokenProvider()), base.leaf, base.chain) }
            .isInstanceOf(IllegalStateException::class.java)
    }

    // endregion

    // region malformed and mutated certificates

    @Test
    fun `M reject W verifyChain() {every truncation of the leaf and of each intermediate}`() {
        // Given
        val (leaf, chain) = base

        // When / Then
        for (n in 0 until leaf.size) assertThat(rejects(leaf.copyOf(n), chain)).describedAs("leaf $n").isTrue
        chain.forEachIndexed { i, der ->
            for (n in 0 until der.size) {
                val cut = chain.toMutableList().also { it[i] = der.copyOf(n) }
                assertThat(rejects(leaf, cut)).describedAs("intermediate $i, $n bytes").isTrue
            }
        }
    }

    @Test
    fun `M reject W verifyChain() {trailing byte after an intermediate}`() {
        // Given
        val (leaf, chain) = base

        // When
        val chainWithTrailingByte = listOf(chain[0] + byteArrayOf(0)) + chain.drop(1)
        val result = verify(CertificateChainVerifier(TEST_PROVIDER), leaf, chainWithTrailingByte)

        // Then
        assertThat((result as? ChainResult.Rejected)?.rule).isEqualTo(SigningRule.CERTIFICATE_ENCODING)
    }

    @Test
    fun `M never accept W verifyChain() {every single-bit flip of the leaf and of each intermediate}`() {
        // Given
        val (leaf, chain) = base
        var count = 0

        // When / Then
        for (m in bitFlips(leaf)) {
            assertThat(rejects(m, chain)).describedAs("leaf flip $count").isTrue
            count++
        }
        chain.forEachIndexed { i, der ->
            for (m in bitFlips(der)) {
                assertThat(rejects(leaf, chain.toMutableList().also { it[i] = m })).isTrue
                count++
            }
        }
        assertThat(count).isEqualTo(8 * (leaf.size + chain.sumOf { it.size }))
    }

    @Test
    fun `M never accept W verifyChain() {seeded random edits}`() {
        // Given
        val (leaf, chain) = base
        val random = Random(SEED)

        // When / Then
        repeat(RANDOM_EDITS) {
            val target = random.nextInt(chain.size + 1)
            if (target == 0) {
                val m = edit(leaf, random)
                if (!m.contentEquals(leaf)) assertThat(rejects(m, chain)).isTrue
            } else {
                val m = edit(chain[target - 1], random)
                if (!m.contentEquals(chain[target - 1])) {
                    val edited = chain.toMutableList().also { certificates -> certificates[target - 1] = m }
                    assertThat(rejects(leaf, edited)).isTrue
                }
            }
        }
    }

    @Test
    fun `M reject W SigningDer read() {length forms, depth and node budget}`() {
        // Given
        val rejected = listOf(
            byteArrayOf(),
            byteArrayOf(0x30),
            byteArrayOf(0x30, 0x80.toByte(), 0x00, 0x00), // indefinite length
            byteArrayOf(0x30, 0x81.toByte(), 0x01, 0x05), // non-minimal long form
            byteArrayOf(0x30, 0x82.toByte(), 0x00, 0x01, 0x05), // non-minimal two-byte form
            byteArrayOf(0x30, 0x83.toByte(), 0x00, 0x00, 0x01, 0x05), // three-byte length
            byteArrayOf(0x1F, 0x01, 0x00), // high tag number
            byteArrayOf(0x02, 0x02, 0x00, 0x01), // non-minimal INTEGER
            byteArrayOf(0x01, 0x01, 0x01), // BOOLEAN that is not 0x00 or 0xFF
            byteArrayOf(0x30, 0x00, 0x00), // trailing byte
            byteArrayOf(0x31, 0x06, 0x02, 0x01, 0x02, 0x02, 0x01, 0x01), // SET OF out of order
            byteArrayOf(0x03, 0x02, 0x07, 0x01), // BIT STRING with nonzero padding bits
            "170d3939313334303030303030305a".decodeHex().toByteArray() // UTCTime with month 13
        )
        var nested = byteArrayOf(0x05, 0x00)
        repeat(25) { nested = byteArrayOf(0x30, nested.size.toByte()) + nested }
        val many = byteArrayOf(0x30, 0x82.toByte(), 0x04, 0xB0.toByte()) +
            ByteArray(1200) { if (it % 2 == 0) 0x05 else 0x00 }

        // When / Then
        rejected.forEachIndexed { i, bytes ->
            assertThatThrownBy { SigningDer.read(bytes) }.describedAs("input $i")
                .isInstanceOf(SigningCheckException::class.java)
        }
        assertThatThrownBy { SigningDer.read(nested) }.describedAs("depth 25")
            .isInstanceOf(SigningCheckException::class.java)
        assertThatThrownBy { SigningDer.read(many) }.describedAs("600 nodes")
            .isInstanceOf(SigningCheckException::class.java)
    }

    @Test
    fun `M fail only with SigningCheckException W SigningDer read() {every prefix, bit flip and random input}`() {
        // Given
        val (leaf, chain) = base
        val certificates = listOf(leaf) + chain
        val random = Random(SEED)
        val inputs = certificates.flatMap { der -> (0..der.size).map { der.copyOf(it) } } +
            certificates.flatMap { bitFlips(it).toList() } +
            List(RANDOM_INPUTS) { ByteArray(random.nextInt(MAX_RANDOM_INPUT_BYTES)).also(random::nextBytes) }

        // When / Then
        // An index error or any other runtime exception from the reader would fail this test.
        inputs.forEachIndexed { i, bytes ->
            try {
                SigningDer.read(bytes)
            } catch (_: SigningCheckException) {
                // The only allowed failure.
            } catch (e: RuntimeException) {
                throw AssertionError("input $i (${bytes.size} bytes) threw ${e::class.java.name}", e)
            }
        }
    }

    @Test
    fun `M return null W DerTime {short, long and random content}`() {
        // Given
        val random = Random(SEED)
        val inputs = (0..GENERALIZED_TIME_INPUT_BYTES).map { size -> ByteArray(size) { '9'.code.toByte() } } +
            List(RANDOM_INPUTS) { ByteArray(random.nextInt(GENERALIZED_TIME_INPUT_BYTES)).also(random::nextBytes) }

        // When / Then
        // An exception from the parse would fail this test.
        inputs.forEachIndexed { i, bytes ->
            val content = bytes.toString(Charsets.US_ASCII)
            assertThat(DerTime.utcTime(content)).describedAs("UTCTime input $i").isNull()
            assertThat(DerTime.generalizedTime(content)).describedAs("GeneralizedTime input $i").isNull()
        }
    }

    // endregion

    // region helpers

    // Android has only the Double version constructor, which the JDK deprecates.
    @Suppress("DEPRECATION")
    private class EmptyProvider : Provider("EmptyTestProvider", 1.0, "Test provider without services")

    // Android has only the Double version constructor, which the JDK deprecates.
    @Suppress("DEPRECATION")
    private class AcceptAllProvider : Provider(NAME, 1.0, "Test provider that accepts every signature") {
        init {
            put("Signature.${SigningAlgorithm.SIGNATURE}", AcceptAll::class.java.name)
            put("KeyFactory.${SigningAlgorithm.KEY}", SunEcKeyFactory::class.java.name)
        }

        class SunEcKeyFactory : KeyFactorySpi() {
            private val delegate = KeyFactory.getInstance(SigningAlgorithm.KEY, TEST_PROVIDER)
            override fun engineGeneratePublic(keySpec: KeySpec?): PublicKey = delegate.generatePublic(keySpec)
            override fun engineGeneratePrivate(keySpec: KeySpec?): PrivateKey = delegate.generatePrivate(keySpec)
            override fun <T : KeySpec?> engineGetKeySpec(key: Key?, keySpec: Class<T>?): T =
                delegate.getKeySpec(key, keySpec)
            override fun engineTranslateKey(key: Key?): Key = delegate.translateKey(key)
        }

        class AcceptAll : SignatureSpi() {
            override fun engineInitVerify(publicKey: PublicKey?) = Unit
            override fun engineInitSign(privateKey: PrivateKey?) = Unit
            override fun engineUpdate(b: Byte) = Unit
            override fun engineUpdate(b: ByteArray?, off: Int, len: Int) = Unit
            override fun engineSign(): ByteArray = ByteArray(0)
            override fun engineVerify(sigBytes: ByteArray?): Boolean = true

            @Deprecated("Deprecated in Java")
            override fun engineSetParameter(param: String?, value: Any?) = Unit

            @Deprecated("Deprecated in Java")
            override fun engineGetParameter(param: String?): Any? = null
        }

        companion object {
            const val NAME = "AcceptAllTestProvider"
        }
    }

    @Suppress("DEPRECATION")
    private class BrokenProvider : Provider(NAME, 1.0, "Test provider whose signature check has a bug") {
        init {
            put("Signature.${SigningAlgorithm.SIGNATURE}", Broken::class.java.name)
            put("KeyFactory.${SigningAlgorithm.KEY}", AcceptAllProvider.SunEcKeyFactory::class.java.name)
        }

        class Broken : SignatureSpi() {
            override fun engineInitVerify(publicKey: PublicKey?) = Unit
            override fun engineInitSign(privateKey: PrivateKey?) = Unit
            override fun engineUpdate(b: Byte) = Unit
            override fun engineUpdate(b: ByteArray?, off: Int, len: Int) = Unit
            override fun engineSign(): ByteArray = ByteArray(0)
            override fun engineVerify(sigBytes: ByteArray?): Boolean = error("Test bug")

            @Deprecated("Deprecated in Java")
            override fun engineSetParameter(param: String?, value: Any?) = Unit

            @Deprecated("Deprecated in Java")
            override fun engineGetParameter(param: String?): Any? = null
        }

        companion object {
            const val NAME = "BrokenTestProvider"
        }
    }

    private data class BaseChain(val leaf: ByteArray, val chain: List<ByteArray>)

    private fun verify(verifier: CertificateChainVerifier, leaf: ByteArray, chain: List<ByteArray>): ChainResult =
        verifier.verifyChain(
            leaf = leaf,
            intermediates = chain,
            environment = ResponseSigningEnvironment(null, listOf(testRoot(baseCase["root_b64"].asString)), LEAF_HOST),
            now = baseCase["now"].asLong,
            created = baseCase["created"].asLong,
            expires = baseCase["expires"].asLong
        )

    private fun rejects(leaf: ByteArray, chain: List<ByteArray>): Boolean =
        verify(CertificateChainVerifier(TEST_PROVIDER), leaf, chain) is ChainResult.Rejected

    private fun bitFlips(b: ByteArray): Sequence<ByteArray> = sequence {
        for (i in b.indices) {
            for (bit in 0 until 8) {
                yield(b.copyOf().also { it[i] = (it[i].toInt() xor (1 shl bit)).toByte() })
            }
        }
    }

    private fun edit(b: ByteArray, random: Random): ByteArray {
        var m = b.copyOf()
        repeat(1 + random.nextInt(4)) {
            val i = if (m.isEmpty()) 0 else random.nextInt(m.size)
            m = when (random.nextInt(5)) {
                0 -> m.copyOf().also { copy -> if (copy.isNotEmpty()) copy[i] = random.nextInt(256).toByte() }
                1 -> m.copyOfRange(0, i) + byteArrayOf(random.nextInt(256).toByte()) + m.copyOfRange(i, m.size)
                2 -> if (m.isEmpty()) m else m.copyOfRange(0, i) + m.copyOfRange(i + 1, m.size)
                3 -> m.copyOf(i)
                else -> m.copyOfRange(0, i) + m.copyOfRange(i, minOf(m.size, i + 1 + random.nextInt(8))) +
                    m.copyOfRange(i, m.size)
            }
        }
        return m
    }

    /** The certificate with its signature BIT STRING replaced by a DER ECDSA-Sig-Value of [r] and [s]. */
    private fun withSignature(cert: ByteArray, r: BigInteger, s: BigInteger): ByteArray {
        val parts = SigningDer.read(cert).sequence()
        fun int(v: BigInteger) = der(0x02, v.toByteArray())
        val sig = der(0x30, int(r) + int(s))
        return der(0x30, parts[0].encoded() + parts[1].encoded() + der(0x03, byteArrayOf(0) + sig))
    }

    private fun der(tag: Int, body: ByteArray): ByteArray {
        val n = body.size
        val length = when {
            n < 0x80 -> byteArrayOf(n.toByte())
            n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
            else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
        }
        return byteArrayOf(tag.toByte()) + length + body
    }

    private companion object {
        const val SEED = 0x5EED_FFE1L
        const val RANDOM_EDITS = 3000
        const val RANDOM_INPUTS = 5000
        const val MAX_RANDOM_INPUT_BYTES = 64
        const val GENERALIZED_TIME_INPUT_BYTES = 16
        const val LEAF_HOST = "ff-cdn.datad0g.com"
        val P256_ORDER = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)

        val baseCase: JsonObject by lazy {
            val stream = checkNotNull(CertificateChainHardeningTest::class.java.classLoader)
                .getResourceAsStream("response-signing-feature-flags-v1/v1-rules.json")
            val group = JsonParser.parseString(checkNotNull(stream).use { it.readBytes() }.toString(Charsets.UTF_8))
            group.asJsonObject.getAsJsonArray("cases").map { it.asJsonObject }.first {
                it.getAsJsonObject("expected").getAsJsonObject("feature-flags-v1")["verdict"].asString == "accept"
            }
        }

        val base: BaseChain by lazy {
            fun bytes(value: String) = checkNotNull(value.decodeBase64()).toByteArray()
            BaseChain(
                bytes(baseCase["leaf_b64"].asString),
                baseCase.getAsJsonArray("intermediates_b64").map { bytes(it.asString) }
            )
        }
    }

    // endregion
}
