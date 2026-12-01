/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

import org.junit.jupiter.api.Test
import java.util.Random

/**
 * Mutates each input of the `valid` vector and checks that no mutation is accepted.
 * The test does every single-bit flip, and also seeded random edits.
 */
internal class MutationFuzzTest {

    private val valid = Fixtures.case("valid")
    private val leaf = Fixtures.read("certs/leaf_valid.der")
    private val intermediate = Fixtures.read("certs/intermediate_us1.der")
    private val root = Fixtures.trustedRoots[0]
    private val seed = 0x5EED_FFE1L

    private fun verify(
        envelope: ByteArray = valid.envelope,
        payload: ByteArray = valid.payload,
        certs: List<ByteArray> = listOf(leaf, intermediate),
        roots: List<ByteArray> = listOf(root)
    ): VerifyResult {
        val v = SignedPayloadVerifier(roots, valid.endpointHostname, { Fixtures.verificationTimeMillis })
        v.addCertificates(certs)
        return v.verify(payload, envelope)
    }

    /** Runs [mutate] on each mutation of [original] and checks that it is rejected. */
    private fun neverAccepted(
        label: String,
        original: ByteArray,
        mutations: Sequence<ByteArray>,
        run: (ByteArray) -> VerifyResult
    ) {
        val kinds = HashMap<RejectKind, Int>()
        var count = 0
        for (m in mutations) {
            if (m.contentEquals(original)) continue
            val result = run(m)
            assertTrue("$label mutation #$count was accepted: ${m.toHex()}", result is VerifyResult.Rejected)
            kinds.merge((result as VerifyResult.Rejected).kind, 1, Int::plus)
            count++
        }
        println("fuzz | $PLATFORM_NAME | $label | $count mutations | all rejected | $kinds")
        assertTrue(count > 0)
    }

    private fun bitFlips(b: ByteArray): Sequence<ByteArray> = sequence {
        for (i in b.indices) {
            for (bit in 0 until 8) {
                val m = b.copyOf()
                m[i] = (m[i].toInt() xor (1 shl bit)).toByte()
                yield(m)
            }
        }
    }

    private fun randomEdits(b: ByteArray, count: Int, random: Random): Sequence<ByteArray> = sequence {
        repeat(count) {
            var m = b.copyOf()
            // 1 to 4 edits on top of each other.
            repeat(1 + random.nextInt(4)) {
                val i = if (m.isEmpty()) 0 else random.nextInt(m.size)
                m = when (random.nextInt(6)) {
                    0 -> m.copyOf().also { if (it.isNotEmpty()) it[i] = random.nextInt(256).toByte() }
                    1 -> m.copyOfRange(0, i) + byteArrayOf(random.nextInt(256).toByte()) + m.copyOfRange(i, m.size)
                    2 -> if (m.isEmpty()) m else m.copyOfRange(0, i) + m.copyOfRange(i + 1, m.size)
                    3 -> m.copyOf(i)
                    4 -> m.copyOfRange(0, i) + m.copyOfRange(i, minOf(m.size, i + 1 + random.nextInt(8))) +
                        m.copyOfRange(i, m.size)
                    else -> m.copyOf().also {
                        if (it.isNotEmpty()) {
                            val j = random.nextInt(it.size)
                            val t = it[i]; it[i] = it[j]; it[j] = t
                        }
                    }
                }
            }
            yield(m)
        }
    }

    @Test
    fun originalIsAccepted() {
        assertEquals(VerifyResult.Accepted, verify())
    }

    @Test
    fun envelopeBitFlips() = neverAccepted("envelope bit flips", valid.envelope, bitFlips(valid.envelope)) {
        verify(envelope = it)
    }

    @Test
    fun envelopeRandomEdits() =
        neverAccepted("envelope random edits", valid.envelope, randomEdits(valid.envelope, 3000, Random(seed))) {
            verify(envelope = it)
        }

    @Test
    fun payloadBitFlips() = neverAccepted("payload bit flips", valid.payload, bitFlips(valid.payload)) {
        verify(payload = it)
    }

    @Test
    fun payloadRandomEdits() =
        neverAccepted("payload random edits", valid.payload, randomEdits(valid.payload, 2000, Random(seed + 1))) {
            verify(payload = it)
        }

    @Test
    fun leafBitFlips() = neverAccepted("leaf DER bit flips", leaf, bitFlips(leaf)) {
        verify(certs = listOf(it, intermediate))
    }

    @Test
    fun leafRandomEdits() =
        neverAccepted("leaf DER random edits", leaf, randomEdits(leaf, 2000, Random(seed + 2))) {
            verify(certs = listOf(it, intermediate))
        }

    @Test
    fun intermediateBitFlips() =
        neverAccepted("intermediate DER bit flips", intermediate, bitFlips(intermediate)) {
            verify(certs = listOf(leaf, it))
        }

    @Test
    fun intermediateRandomEdits() = neverAccepted(
        "intermediate DER random edits",
        intermediate,
        randomEdits(intermediate, 2000, Random(seed + 3))
    ) { verify(certs = listOf(leaf, it)) }

    @Test
    fun rootBitFlips() {
        // webpki and libdd-rc use a root only as a trust anchor: its subject, its key and
        // its name constraints. They do not check the root self-signature, serial or
        // validity. So a flip is rejected exactly when it changes the anchor fields.
        val original = ParsedCertificate.parse(root)!!
        var acceptedSameAnchor = 0
        var rejected = 0
        for (m in bitFlips(root)) {
            val parsed = ParsedCertificate.parse(m)
            val sameAnchor = parsed != null &&
                parsed.subject.encodedEquals(original.subject) &&
                parsed.spki.encodedEquals(original.spki) &&
                parsed.skiHex == original.skiHex &&
                parsed.nameConstraints == null
            val result = try {
                verify(roots = listOf(m))
            } catch (e: IllegalArgumentException) {
                VerifyResult.Rejected(RejectKind.CHAIN_BUILD, "root rejected by constructor")
            }
            if (result == VerifyResult.Accepted) {
                assertTrue("root flip accepted but anchor fields changed: ${m.toHex()}", sameAnchor)
                acceptedSameAnchor++
            } else {
                rejected++
            }
        }
        println(
            "fuzz | $PLATFORM_NAME | root DER bit flips | ${acceptedSameAnchor + rejected} mutations | " +
                "$rejected rejected, $acceptedSameAnchor accepted with unchanged anchor fields"
        )
    }

    @Test
    fun clockProperty() {
        // Accepted if and only if notBefore <= t <= notAfter for every certificate (2025-01-01 to 2034-01-01).
        val notBefore = 1735689600L
        val notAfter = 2019686400L
        val random = Random(seed + 4)
        val times = (0 until 1000).map { random.nextLong() ushr 23 } + // 0 to about year 2039, in ms.
            listOf(notBefore, notAfter, notBefore - 1, notAfter + 1).map { it * 1000 } +
            listOf(notAfter * 1000 + 999, notBefore * 1000 - 1, -1L, 0L, Long.MAX_VALUE, Long.MIN_VALUE)
        for (pkix in listOf(true, false)) {
            for (t in times) {
                val v = Fixtures.verifierFor(valid, usePlatformPkix = pkix, timeMillis = t)
                val seconds = Math.floorDiv(t, 1000L)
                val want = seconds in notBefore..notAfter
                val result = v.verify(valid.payload, valid.envelope)
                assertEquals("t=$t pkix=$pkix: $result", want, result == VerifyResult.Accepted)
                if (!want) {
                    val kind = (result as VerifyResult.Rejected).kind
                    assertEquals(
                        if (seconds <
                            notBefore
                        ) {
                            RejectKind.CERT_NOT_YET_VALID
                        } else {
                            RejectKind.CERT_EXPIRED
                        },
                        kind
                    )
                }
            }
        }
    }

    @Test
    fun otherHostnamesAreRejected() {
        val random = Random(seed + 5)
        val letters = "abcdefghijklmnopqrstuvwxyz0123456789-"
        repeat(300) {
            val label = String(CharArray(1 + random.nextInt(10)) { letters[random.nextInt(26)] })
            for (host in listOf("$label.datadoghq.com", "config.$label.com", "$label.config.datadoghq.com")) {
                if (host == valid.endpointHostname) continue
                val v = SignedPayloadVerifier(Fixtures.trustedRoots, host, { Fixtures.verificationTimeMillis })
                v.addCertificates(valid.certs)
                val result = v.verify(valid.payload, valid.envelope)
                assertEquals(host, RejectKind.LEAF_NAME_MISMATCH, (result as VerifyResult.Rejected).kind)
            }
        }
    }
}
