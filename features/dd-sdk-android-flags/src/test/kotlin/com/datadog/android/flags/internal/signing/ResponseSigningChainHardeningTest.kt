/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Headers
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.math.BigInteger
import java.security.PrivateKey
import java.security.Provider
import java.security.PublicKey
import java.security.Security
import java.security.SignatureSpi
import java.util.Random

/**
 * Hardening of the one X.509 chain parser (the v1 chain rules): the pinned crypto provider, the signature value
 * range, and malformed or mutated certificates. The inputs come from the shared v1 corpus case `valid-current`.
 */
internal class ResponseSigningChainHardeningTest {

    @AfterEach
    fun `tear down`() {
        SigningProvider.nameOverride = null
        Security.removeProvider(AcceptAllProvider.NAME)
    }

    // region crypto provider

    @Test
    fun `M use the pinned provider W SigningProvider {desktop JVM}`() {
        assertThat(SigningProvider.get().name).isEqualTo(SigningProvider.JVM)
    }

    @Test
    fun `M fail closed W verification() {pinned provider missing}`() {
        // Given
        SigningProvider.nameOverride = "MissingProvider"

        // When
        val result = verify(case("valid-current"))

        // Then
        assertThat(result.proof).isNull()
        assertThat(result.failure).isEqualTo(ResponseSigningFailureReason.UNAVAILABLE_CRYPTO)
        assertThat(result.rule).isEqualTo(ResponseSigningV1.CRYPTO_PROVIDER)
    }

    @Test
    fun `M ignore a provider at position 1 W verification() {provider accepts every signature}`() {
        // Given: an app provider that accepts every ECDSA signature, before the platform providers.
        Security.insertProviderAt(AcceptAllProvider(), 1)

        // When
        val valid = verify(case("valid-current"))
        val tampered = verify(case("cryptographic-signature-tampering"))

        // Then
        assertThat(valid.failure).isNull()
        assertThat(tampered.proof).isNull()
        assertThat(tampered.rule).isEqualTo(ResponseSigningV1.SIGNATURE_MISMATCH)
    }

    // endregion

    // region signature value range

    @Test
    fun `M reject W chain() {intermediate signature r or s equal to n or more}`() {
        val (leaf, chain) = certificates()
        for ((name, r, s) in listOf(
            Triple("r = n", P256_N, BigInteger.ONE),
            Triple("s = n", BigInteger.ONE, P256_N),
            Triple("r = 2^256 - 1", BigInteger.ONE.shiftLeft(256) - BigInteger.ONE, BigInteger.ONE)
        )) {
            val mutated = withSignature(chain[0], r, s)
            assertThat(chainRejects(leaf, listOf(mutated) + chain.drop(1))).describedAs(name).isTrue
        }
    }

    // endregion

    // region malformed and mutated certificates

    @Test
    fun `M accept W chain() {unchanged corpus chain}`() {
        val (leaf, chain) = certificates()
        assertThat(chainRejects(leaf, chain)).isFalse
    }

    @Test
    fun `M reject W chain() {every truncation of the leaf and of each intermediate}`() {
        val (leaf, chain) = certificates()
        for (n in 0 until leaf.size) assertThat(chainRejects(leaf.copyOf(n), chain)).describedAs("leaf $n").isTrue
        chain.forEachIndexed { i, der ->
            for (n in 0 until der.size) {
                val cut = chain.toMutableList().also { it[i] = der.copyOf(n) }
                assertThat(chainRejects(leaf, cut)).describedAs("intermediate $i, $n bytes").isTrue
            }
        }
    }

    @Test
    fun `M reject W chain() {trailing byte after a certificate}`() {
        val (leaf, chain) = certificates()
        assertThat(chainRejects(leaf + byteArrayOf(0), chain)).isTrue
        assertThat(chainRejects(leaf, listOf(chain[0] + byteArrayOf(0)) + chain.drop(1))).isTrue
    }

    @Test
    fun `M never accept W chain() {every single-bit flip of the leaf and of each intermediate}`() {
        val (leaf, chain) = certificates()
        var count = 0
        for (m in bitFlips(leaf)) {
            assertThat(chainRejects(m, chain)).describedAs("leaf flip $count").isTrue
            count++
        }
        chain.forEachIndexed { i, der ->
            for (m in bitFlips(der)) {
                assertThat(chainRejects(leaf, chain.toMutableList().also { it[i] = m })).isTrue
                count++
            }
        }
        assertThat(count).isEqualTo(8 * (leaf.size + chain.sumOf { it.size }))
    }

    @Test
    fun `M never accept W chain() {seeded random edits}`() {
        val (leaf, chain) = certificates()
        val random = Random(SEED)
        repeat(RANDOM_EDITS) {
            val target = random.nextInt(chain.size + 1)
            if (target == 0) {
                val m = edit(leaf, random)
                if (!m.contentEquals(leaf)) assertThat(chainRejects(m, chain)).isTrue
            } else {
                val m = edit(chain[target - 1], random)
                if (!m.contentEquals(chain[target - 1])) {
                    val edited = chain.toMutableList().also { certificates -> certificates[target - 1] = m }
                    assertThat(chainRejects(leaf, edited)).isTrue
                }
            }
        }
    }

    @Test
    fun `M reject W SigningDer read() {length forms, depth and node budget}`() {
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
            byteArrayOf(0x30, 0x00, 0x00) // trailing byte
        )
        rejected.forEachIndexed { i, bytes ->
            assertThat(runCatching { SigningDer.read(bytes) }.isFailure).describedAs("input $i").isTrue
        }
        // 25 nested SEQUENCEs, over the depth limit of 24.
        var nested = byteArrayOf(0x05, 0x00)
        repeat(25) { nested = byteArrayOf(0x30, nested.size.toByte()) + nested }
        assertThat(runCatching { SigningDer.read(nested) }.isFailure).isTrue
        // 600 NULLs in one SEQUENCE, over the node budget of 512.
        val many = ByteArray(1200) { if (it % 2 == 0) 0x05 else 0x00 }
        assertThat(
            runCatching {
                SigningDer.read(byteArrayOf(0x30, 0x82.toByte(), 0x04, 0xB0.toByte()) + many)
            }.isFailure
        )
            .isTrue
    }

    // endregion

    // region helpers

    // Android has only the Double version constructor, which the JDK deprecates.
    @Suppress("DEPRECATION")
    private class AcceptAllProvider : Provider(NAME, 1.0, "Test provider that accepts every signature") {
        init {
            put("Signature.SHA256withECDSA", AcceptAll::class.java.name)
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

    private fun verify(case: JsonObject): ResponseSigningVerifier.Verification {
        val anchor = case["anchor_der_base64"]?.asString ?: corpus["anchor_der_base64"].asString
        val response = case.getAsJsonObject("response")
        return ResponseSigningVerifier(listOf(anchor)).verification(
            request(case.getAsJsonObject("request")),
            response["status"].asInt,
            headers(response),
            bytes(response["body_base64"].asString),
            case["now"].asLong
        )
    }

    /** The leaf and the intermediates of `valid-current`. */
    private fun certificates(): Pair<ByteArray, List<ByteArray>> {
        val headers = headers(case("valid-current").getAsJsonObject("response"))
        val leaf = bytes(checkNotNull(headers[ResponseSigningVerifier.PREFIX + "signing-certificate"]))
        val chain = checkNotNull(headers[ResponseSigningVerifier.PREFIX + "signing-chain"]).split(',').map { bytes(it) }
        return leaf to chain
    }

    /** True if the chain rules reject (any [SigningCheckException]). */
    private fun chainRejects(leaf: ByteArray, chain: List<ByteArray>): Boolean {
        val case = case("valid-current")
        val anchor = corpus["anchor_der_base64"].asString
        val input = checkNotNull(headers(case.getAsJsonObject("response"))["signature-input"])
        val created = Regex(";created=([0-9]+)").find(input)!!.groupValues[1].toLong()
        val expires = Regex(";expires=([0-9]+)").find(input)!!.groupValues[1].toLong()
        return try {
            ResponseSigningVerifier(listOf(anchor)).chain(leaf, chain, case["now"].asLong, created, expires)
            false
        } catch (_: SigningCheckException) {
            true
        }
    }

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
        return der(0x30, parts[0].encoded + parts[1].encoded + der(0x03, byteArrayOf(0) + sig))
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

    private fun case(id: String): JsonObject =
        corpus.getAsJsonArray("cases").map { it.asJsonObject }.single { it["id"].asString == id }

    private fun request(json: JsonObject): Request = Request.Builder()
        .url(json["url"].asString)
        .method(json["method"].asString, bytes(json["body_base64"].asString).toRequestBody(null))
        .headers(headerList(json))
        .build()

    private fun headers(response: JsonObject): Headers = headerList(response)

    private fun headerList(json: JsonObject): Headers = Headers.Builder().apply {
        json.getAsJsonArray("headers").forEach {
            addUnsafeNonAscii(it.asJsonArray[0].asString, it.asJsonArray[1].asString)
        }
    }.build()

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    private companion object {
        const val SEED = 0x5EED_FFE1L
        const val RANDOM_EDITS = 3000
        val P256_N = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)

        val corpus: JsonObject by lazy {
            val stream = checkNotNull(ResponseSigningChainHardeningTest::class.java.classLoader)
                .getResourceAsStream("response-signing-v1/corpus.json")
            JsonParser.parseString(checkNotNull(stream).use { it.readBytes() }.toString(Charsets.UTF_8)).asJsonObject
        }
    }

    // endregion
}
