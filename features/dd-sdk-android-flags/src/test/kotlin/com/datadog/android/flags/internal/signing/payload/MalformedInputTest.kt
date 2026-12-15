/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

import org.junit.jupiter.api.Test
import java.math.BigInteger

/** Malformed envelopes, signatures, certificates and constructor inputs. */
internal class MalformedInputTest {

    private val valid = Fixtures.case("valid")
    private val verifier = Fixtures.verifierFor(valid)
    private val certId = Fixtures.hex(valid.certIdHex)
    private val signature = Fixtures.base64(valid.signatureB64)

    private fun kindOf(result: VerifyResult): RejectKind? = (result as? VerifyResult.Rejected)?.kind

    private fun assertRejected(
        kind: RejectKind,
        envelope: ByteArray,
        payload: ByteArray = valid.payload,
        v: SignedPayloadVerifier = verifier
    ) {
        val result = v.verify(payload, envelope)
        assertEquals("result $result", kind, kindOf(result))
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    // Envelope (DetachedSignature protobuf).

    @Test
    fun validEnvelopeIsAccepted() {
        assertEquals(VerifyResult.Accepted, verifier.verify(valid.payload, valid.envelope))
    }

    @Test
    fun emptyEnvelope() = assertRejected(RejectKind.MALFORMED_ENVELOPE, ByteArray(0))

    @Test
    fun everyTruncatedEnvelope() {
        val env = valid.envelope
        for (n in 0 until env.size) assertRejected(RejectKind.MALFORMED_ENVELOPE, env.copyOf(n))
    }

    @Test
    fun badVarints() {
        // A key varint that never ends.
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x80))
        assertRejected(RejectKind.MALFORMED_ENVELOPE, ByteArray(11) { 0x80.toByte() })
        // A key varint of 11 bytes.
        assertRejected(RejectKind.MALFORMED_ENVELOPE, ByteArray(10) { 0x8A.toByte() } + bytes(0x00))
        // The 10th byte holds more than the top bit of 64 bits.
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x0A) + ByteArray(9) { 0xFF.toByte() } + bytes(0x02))
        // A length varint that never ends.
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x0A, 0xFF, 0xFF))
        // A length of 2^63 (negative as a signed long).
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x0A) + ByteArray(9) { 0x80.toByte() } + bytes(0x01))
        // A length of 2^32 + 20, which is wrong if it is cut to 32 bits.
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x0A, 0x94, 0x80, 0x80, 0x80, 0x10) + certId)
        // Field number 0.
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x02, 0x00) + valid.envelope)
    }

    @Test
    fun lengthPastEndOfInput() {
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x0A, 0x7F) + certId)
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x0A, 0x14) + certId + bytes(0x12, 0x50) + signature)
    }

    @Test
    fun certIdLengths() {
        assertRejected(RejectKind.MALFORMED_ENVELOPE, Fixtures.envelope(ByteArray(0), signature))
        assertRejected(RejectKind.MALFORMED_ENVELOPE, Fixtures.envelope(ByteArray(15) { 1 }, signature))
        assertRejected(RejectKind.MISSING_LEAF_CERT, Fixtures.envelope(ByteArray(16) { 1 }, signature))
        assertRejected(RejectKind.MISSING_LEAF_CERT, Fixtures.envelope(ByteArray(64) { 1 }, signature))
        assertRejected(RejectKind.MALFORMED_ENVELOPE, Fixtures.envelope(ByteArray(65) { 1 }, signature))
        assertRejected(RejectKind.MALFORMED_ENVELOPE, Fixtures.envelope(ByteArray(1000) { 1 }, signature))
        // The leaf SKI with one more byte.
        assertRejected(RejectKind.MISSING_LEAF_CERT, Fixtures.envelope(certId + bytes(0), signature))
    }

    @Test
    fun largeEnvelopeIsAcceptedLikeProst() {
        // prost has no size limit. A large unknown field is skipped.
        val big = Fixtures.envelope(certId, signature) + bytes(0x1A, 0xFF, 0x1F) + ByteArray(0xFFF)
        assertEquals(VerifyResult.Accepted, verifier.verify(valid.payload, big))
    }

    @Test
    fun missingAndMistypedFields() {
        // A missing field is empty: cert_id then has a bad length, and the signature is empty.
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x0A, certId.size) + certId)
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x12, signature.size) + signature)
        // cert_id as a varint (wire type 0), and signature as fixed32 (wire type 5).
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x08, 0x01) + valid.envelope)
        assertRejected(RejectKind.MALFORMED_ENVELOPE, valid.envelope + bytes(0x15, 1, 2, 3, 4))
        // A group that does not end, an end group without a start, and wire types 6 and 7.
        for (key in listOf(0x1B, 0x1C, 0x1E, 0x1F)) {
            assertRejected(
                RejectKind.MALFORMED_ENVELOPE,
                valid.envelope + bytes(key)
            )
        }
    }

    @Test
    fun repeatedFieldKeepsTheLastValueLikeProst() {
        val other = ByteArray(20) { 7 }
        assertEquals(
            VerifyResult.Accepted,
            verifier.verify(
                valid.payload,
                Fixtures.envelope(other, signature) + valid.envelope
            )
        )
        assertRejected(RejectKind.MISSING_LEAF_CERT, valid.envelope + bytes(0x0A, other.size) + other)
        assertRejected(RejectKind.SIGNATURE, valid.envelope + bytes(0x12, 3, 0x30, 0x01, 0x00))
    }

    @Test
    fun groupsAreSkippedLikeProst() {
        // Field 3, start group (wire type 3), one varint field, end group (wire type 4).
        val group = bytes(0x1B, 0x08, 0x01, 0x1C)
        assertEquals(VerifyResult.Accepted, verifier.verify(valid.payload, group + valid.envelope))
        // The end group must have the same field number.
        assertRejected(RejectKind.MALFORMED_ENVELOPE, bytes(0x1B, 0x24) + valid.envelope)
    }

    @Test
    fun unknownFieldsAreSkipped() {
        val extra =
            bytes(0x18, 0x96, 0x01) + bytes(0x21) + ByteArray(8) + bytes(0x2A, 0x02, 0x01, 0x02) + bytes(0x35) +
                ByteArray(4)
        assertEquals(VerifyResult.Accepted, verifier.verify(valid.payload, extra + valid.envelope))
        assertEquals(VerifyResult.Accepted, verifier.verify(valid.payload, valid.envelope + extra))
        // Truncated unknown fields.
        assertRejected(RejectKind.MALFORMED_ENVELOPE, valid.envelope + bytes(0x21, 0, 0))
        assertRejected(RejectKind.MALFORMED_ENVELOPE, valid.envelope + bytes(0x35, 0))
    }

    // Payload signature.

    @Test
    fun emptyAndOversizedSignatures() {
        // libdd-rc checks these lengths in the envelope, before the leaf lookup.
        assertRejected(RejectKind.MALFORMED_ENVELOPE, Fixtures.envelope(certId, ByteArray(0)))
        assertRejected(
            RejectKind.MALFORMED_ENVELOPE,
            Fixtures.envelope(
                certId,
                signature + ByteArray(121 - signature.size)
            )
        )
        assertRejected(RejectKind.SIGNATURE, Fixtures.envelope(certId, ByteArray(120) { 0x30 }))
    }

    @Test
    fun emptyPayloadWithSignatureOverOtherPayload() {
        assertRejected(RejectKind.SIGNATURE, valid.envelope, payload = ByteArray(0))
    }

    @Test
    fun nonStrictDerSignatures() {
        val (r, s) = decodeSignature(signature)
        val n = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
        val cases = mapOf(
            "trailing byte" to signature + bytes(0x00),
            "long-form length" to encodeSignature(r, s, longForm = true),
            "padded r" to encodeSignature(r, s, padR = true),
            "r = 0" to encodeSignature(BigInteger.ZERO, s),
            "r = n" to encodeSignature(n, s),
            "s = n + s" to encodeSignature(r, n + s),
            "negative r" to
                encodeRaw(byteArrayOf(0x80.toByte()) + r.toByteArray().dropWhile { it == 0.toByte() }, s.toByteArray()),
            "BIT STRING tag" to byteArrayOf(0x03) + signature.copyOfRange(1, signature.size)
        )
        for ((name, sig) in cases) {
            val result = verifier.verify(valid.payload, Fixtures.envelope(certId, sig))
            assertEquals(name, RejectKind.SIGNATURE, kindOf(result))
        }
    }

    @Test
    fun highSSignatureIsAcceptedLikeLibddRc() {
        // ECDSA math accepts (r, n - s). aws-lc in libdd-rc does too. This is malleability,
        // not a forgery: the signer key still signed this payload.
        val (r, s) = decodeSignature(signature)
        val n = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
        val result = verifier.verify(valid.payload, Fixtures.envelope(certId, encodeSignature(r, n - s)))
        assertEquals(VerifyResult.Accepted, result)
    }

    // Certificates.

    @Test
    fun everyTruncatedLeafIsSkipped() {
        val leaf = Fixtures.read("certs/leaf_valid.der")
        val intermediate = Fixtures.read("certs/intermediate_us1.der")
        for (n in 0 until leaf.size) {
            val v =
                SignedPayloadVerifier(Fixtures.trustedRoots, valid.endpointHostname, {
                    Fixtures.verificationTimeMillis
                })
            v.addCertificates(listOf(leaf.copyOf(n), intermediate))
            assertRejected(RejectKind.MISSING_LEAF_CERT, valid.envelope, v = v)
        }
    }

    @Test
    fun everyTruncatedIntermediateIsSkipped() {
        val leaf = Fixtures.read("certs/leaf_valid.der")
        val intermediate = Fixtures.read("certs/intermediate_us1.der")
        for (n in 0 until intermediate.size) {
            val v =
                SignedPayloadVerifier(Fixtures.trustedRoots, valid.endpointHostname, {
                    Fixtures.verificationTimeMillis
                })
            v.addCertificates(listOf(leaf, intermediate.copyOf(n)))
            assertRejected(RejectKind.CHAIN_BUILD, valid.envelope, v = v)
        }
    }

    @Test
    fun trailingBytesAfterCertificateAreSkipped() {
        val v =
            SignedPayloadVerifier(Fixtures.trustedRoots, valid.endpointHostname, { Fixtures.verificationTimeMillis })
        v.addCertificates(
            listOf(Fixtures.read("certs/leaf_valid.der") + bytes(0), Fixtures.read("certs/intermediate_us1.der"))
        )
        assertRejected(RejectKind.MISSING_LEAF_CERT, valid.envelope, v = v)
    }

    @Test
    fun emptyAndGarbageCertificates() {
        val v =
            SignedPayloadVerifier(Fixtures.trustedRoots, valid.endpointHostname, { Fixtures.verificationTimeMillis })
        v.addCertificates(emptyList())
        v.addCertificates(
            listOf(
                ByteArray(0),
                bytes(0x30),
                bytes(0x30, 0x00),
                bytes(0x30, 0x80, 0x00, 0x00),
                ByteArray(100) {
                    0x30
                }
            )
        )
        assertRejected(RejectKind.MISSING_LEAF_CERT, valid.envelope, v = v)
        v.addCertificates(valid.certs)
        assertEquals(VerifyResult.Accepted, v.verify(valid.payload, valid.envelope))
    }

    @Test
    fun addingUnrelatedCertificatesKeepsEarlierOnes() {
        val v =
            SignedPayloadVerifier(Fixtures.trustedRoots, valid.endpointHostname, { Fixtures.verificationTimeMillis })
        v.addCertificates(valid.certs)
        v.addCertificates(listOf(Fixtures.read("certs/leaf_eu.der")))
        assertEquals(VerifyResult.Accepted, v.verify(valid.payload, valid.envelope))
    }

    // Constructor.

    @Test
    fun constructorRejectsBadInputs() {
        val clock = { Fixtures.verificationTimeMillis }
        val bad = listOf<() -> Unit>(
            { SignedPayloadVerifier(listOf(ByteArray(0)), "config.datadoghq.com", clock) },
            { SignedPayloadVerifier(listOf(Fixtures.trustedRoots[0].copyOf(100)), "config.datadoghq.com", clock) },
            { SignedPayloadVerifier(Fixtures.trustedRoots, "", clock) },
            { SignedPayloadVerifier(Fixtures.trustedRoots, "config datadoghq.com", clock) },
            { SignedPayloadVerifier(Fixtures.trustedRoots, "config..datadoghq.com", clock) },
            { SignedPayloadVerifier(Fixtures.trustedRoots, "*.datadoghq.com", clock) },
            { SignedPayloadVerifier(Fixtures.trustedRoots, "cönfig.datadoghq.com", clock) },
            { SignedPayloadVerifier(Fixtures.trustedRoots, "config.datadoghq.com..", clock) },
            { SignedPayloadVerifier(Fixtures.trustedRoots, ".", clock) }
        )
        for ((i, block) in bad.withIndex()) {
            try {
                block()
                fail("case $i must throw")
            } catch (e: IllegalArgumentException) {
                // Expected.
            }
        }
    }

    @Test
    fun noTrustedRootGivesChainBuild() {
        // libdd-rc accepts an empty root set. No chain then reaches a root.
        val v = SignedPayloadVerifier(emptyList(), valid.endpointHostname, { Fixtures.verificationTimeMillis })
        v.addCertificates(valid.certs)
        assertRejected(RejectKind.CHAIN_BUILD, valid.envelope, v = v)
    }

    @Test
    fun hostnameIsCaseInsensitiveAndAllowsTrailingDot() {
        for (host in listOf("CONFIG.DATADOGHQ.COM", "config.datadoghq.com.")) {
            val v = SignedPayloadVerifier(Fixtures.trustedRoots, host, { Fixtures.verificationTimeMillis })
            v.addCertificates(valid.certs)
            assertEquals(host, VerifyResult.Accepted, v.verify(valid.payload, valid.envelope))
        }
    }

    private fun decodeSignature(sig: ByteArray): Pair<BigInteger, BigInteger> {
        val r = DerReader.single(sig, DerReader.SEQUENCE).reader()
        return BigInteger(r.read(DerReader.INTEGER).value()) to BigInteger(r.read(DerReader.INTEGER).value())
    }

    private fun encodeSignature(
        r: BigInteger,
        s: BigInteger,
        longForm: Boolean = false,
        padR: Boolean = false
    ): ByteArray {
        val rb = (if (padR) byteArrayOf(0) else ByteArray(0)) + r.toByteArray()
        return encodeRaw(rb, s.toByteArray(), longForm)
    }

    private fun encodeRaw(r: ByteArray, s: ByteArray, longForm: Boolean = false): ByteArray {
        val body = byteArrayOf(0x02, r.size.toByte()) + r + byteArrayOf(0x02, s.size.toByte()) + s
        val len = if (longForm) byteArrayOf(0x81.toByte(), body.size.toByte()) else byteArrayOf(body.size.toByte())
        return byteArrayOf(0x30) + len + body
    }
}
