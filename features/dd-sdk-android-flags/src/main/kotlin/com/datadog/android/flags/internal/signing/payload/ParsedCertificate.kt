/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/** A SAN entry or a name constraint base. [tag] is the full DER tag byte. */
internal class GeneralName(val tag: Int, val value: ByteArray) {
    companion object {
        const val DNS = 0x82
        const val URI = 0x86
        const val IP = 0x87
        const val DIRECTORY = 0xA4

        private val KNOWN_TAGS = setOf(0xA0, 0x81, DNS, 0xA3, DIRECTORY, 0xA5, URI, IP, 0x88)

        fun parse(tlv: Tlv): GeneralName {
            if (tlv.tag !in KNOWN_TAGS) throw DerException("unknown GeneralName tag 0x%02x".format(tlv.tag))
            return GeneralName(tlv.tag, tlv.value())
        }
    }
}

internal class NameConstraints(val permitted: List<GeneralName>?, val excluded: List<GeneralName>?)

/**
 * The fields of an X.509 v3 certificate that the verifier checks.
 *
 * [parse] returns null when the certificate cannot be read at all, or when it has no
 * SKI or no AKI keyIdentifier of 16 to 64 bytes. libdd-rc cannot load such a certificate.
 * Other rule failures are kept in [deferredError] and cause a rejection only when the
 * certificate is in a chain, as in webpki.
 */
internal class ParsedCertificate private constructor(
    val der: ByteArray,
    val tbs: Tlv,
    val signatureAlgorithm: Tlv,
    val signatureValue: ByteArray,
    val issuer: Tlv,
    val subject: Tlv,
    val spki: Tlv,
    val notBefore: Long,
    val notAfter: Long,
    val ski: ByteArray,
    val aki: ByteArray,
    /** False if there is no basicConstraints extension. */
    val isCa: Boolean,
    val pathLen: Int?,
    /** Null if there is no EKU extension. Each entry is the DER value of one OID. */
    val eku: List<ByteArray>?,
    val subjectAltNames: List<GeneralName>,
    val nameConstraints: NameConstraints?,
    /** The keyUsage bits, bit 0 is digitalSignature. Null if there is no keyUsage extension. */
    val keyUsage: Int?,
    val deferredError: Pair<RejectKind, String>?
) {
    val skiHex: String = ski.toHex()
    val akiHex: String = aki.toHex()

    companion object {
        const val MIN_KEY_ID = 16
        const val MAX_KEY_ID = 64

        // OID value bytes for id-ce (2.5.29) extensions.
        private val ID_CE = byteArrayOf(0x55, 0x1D)
        private const val KEY_USAGE = 15
        private const val SUBJECT_KEY_ID = 14
        private const val SUBJECT_ALT_NAME = 17
        private const val BASIC_CONSTRAINTS = 19
        private const val NAME_CONSTRAINTS = 30
        private const val CRL_DISTRIBUTION_POINTS = 31
        private const val AUTHORITY_KEY_ID = 35
        private const val EXT_KEY_USAGE = 37

        /** The extensions that webpki processes, so they can be critical. */
        private val UNDERSTOOD_CRITICAL = setOf(
            KEY_USAGE,
            SUBJECT_ALT_NAME,
            BASIC_CONSTRAINTS,
            NAME_CONSTRAINTS,
            CRL_DISTRIBUTION_POINTS,
            EXT_KEY_USAGE
        )

        // 1.3.6.1.4.1.11129.2.4.2, the SCT list. webpki understands it.
        private val SCT_LIST = byteArrayOf(0x2B, 0x06, 0x01, 0x04, 0x01, 0xD6.toByte(), 0x79, 0x02, 0x04, 0x02)

        fun parse(der: ByteArray): ParsedCertificate? = try {
            parseOrThrow(der)
        } catch (e: DerException) {
            null
        } catch (e: RuntimeException) {
            // Not expected. Fail closed if a parser bug throws on hostile input.
            null
        }

        private fun parseOrThrow(der: ByteArray): ParsedCertificate? {
            var deferred: Pair<RejectKind, String>? = null
            fun defer(kind: RejectKind, message: String) {
                if (deferred == null) deferred = kind to message
            }

            val cert = DerReader.single(der, DerReader.SEQUENCE).reader()
            val tbs = cert.read(DerReader.SEQUENCE)
            val outerAlg = cert.read(DerReader.SEQUENCE)
            val sigBits = cert.read(DerReader.BIT_STRING)
            cert.expectEnd()
            if (sigBits.length < 1 || der[sigBits.start].toInt() != 0) throw DerException("signature has unused bits")
            val signatureValue = der.copyOfRange(sigBits.start + 1, sigBits.end)

            val t = tbs.reader()
            val version = t.readOptional(0xA0)
            if (version == null) {
                defer(RejectKind.UNSUPPORTED, "certificate is not X.509 v3")
            } else {
                val v = DerReader.single(version.value(), DerReader.INTEGER)
                if (v.length != 1 ||
                    v.buf[v.start].toInt() != 2
                ) {
                    defer(RejectKind.UNSUPPORTED, "certificate is not X.509 v3")
                }
            }
            t.read(DerReader.INTEGER) // The serial number. webpki accepts any INTEGER.
            val innerAlg = t.read(DerReader.SEQUENCE)
            if (!innerAlg.encodedEquals(
                    outerAlg
                )
            ) {
                defer(RejectKind.CERT_MALFORMED, "inner and outer signature algorithms differ")
            }
            val issuer = t.read(DerReader.SEQUENCE)
            val validity = t.read(DerReader.SEQUENCE).reader()
            val notBefore = readTime(validity.read())
            val notAfter = readTime(validity.read())
            validity.expectEnd()
            if (notBefore > notAfter) defer(RejectKind.CERT_MALFORMED, "notBefore is after notAfter")
            val subject = t.read(DerReader.SEQUENCE)
            val spki = t.read(DerReader.SEQUENCE)

            var ski: ByteArray? = null
            var aki: ByteArray? = null
            var basicConstraints: Tlv? = null
            var eku: List<ByteArray>? = null
            var san: List<GeneralName> = emptyList()
            var nameConstraints: NameConstraints? = null
            var keyUsage: Int? = null
            val seen = HashSet<String>()

            if (!t.atEnd()) {
                // webpki rejects issuerUniqueID and subjectUniqueID: only [3] can follow.
                val extensions = DerReader.single(t.read(0xA3).value(), DerReader.SEQUENCE).reader()
                t.expectEnd()
                while (!extensions.atEnd()) {
                    val ext = extensions.read(DerReader.SEQUENCE).reader()
                    val oid = ext.read(DerReader.OID)
                    val criticalTlv = ext.readOptional(DerReader.BOOLEAN)
                    val critical = criticalTlv != null && readBoolean(criticalTlv)
                    val value = ext.read(DerReader.OCTET_STRING).value()
                    ext.expectEnd()

                    val oidBytes = oid.value()
                    if (!seen.add(oidBytes.toHex())) throw DerException("duplicate extension")
                    val id = if (oidBytes.size == 3 && oidBytes[0] == ID_CE[0] && oidBytes[1] == ID_CE[1]) {
                        oidBytes[2].toInt() and 0xFF
                    } else {
                        -1
                    }
                    when (id) {
                        SUBJECT_KEY_ID -> ski = DerReader.single(value, DerReader.OCTET_STRING).value()
                        AUTHORITY_KEY_ID -> aki = readAkiKeyId(value)
                        BASIC_CONSTRAINTS -> basicConstraints = DerReader.single(value, DerReader.SEQUENCE)
                        EXT_KEY_USAGE -> {
                            val r = DerReader.single(value, DerReader.SEQUENCE).reader()
                            val oids = ArrayList<ByteArray>()
                            while (!r.atEnd()) oids.add(r.read(DerReader.OID).value())
                            if (oids.isEmpty()) defer(RejectKind.CERT_MALFORMED, "empty EKU extension")
                            eku = oids
                        }
                        SUBJECT_ALT_NAME -> san = readGeneralNames(DerReader.single(value, DerReader.SEQUENCE).reader())
                        NAME_CONSTRAINTS -> nameConstraints = readNameConstraints(value)
                        KEY_USAGE -> keyUsage = readKeyUsage(value)
                    }
                    val understood = id in UNDERSTOOD_CRITICAL || oidBytes.contentEquals(SCT_LIST)
                    if (critical &&
                        !understood
                    ) {
                        defer(RejectKind.UNSUPPORTED, "unsupported critical extension ${oidBytes.toHex()}")
                    }
                }
            }

            var isCa = false
            var pathLen: Int? = null
            basicConstraints?.reader()?.let { r ->
                r.readOptional(DerReader.BOOLEAN)?.let { isCa = readBoolean(it) }
                r.readOptional(DerReader.INTEGER)?.let { pathLen = readSmallUnsigned(it) }
                r.expectEnd()
            }

            val skiValue = ski ?: return null
            val akiValue = aki ?: return null
            if (skiValue.size !in MIN_KEY_ID..MAX_KEY_ID || akiValue.size !in MIN_KEY_ID..MAX_KEY_ID) return null

            return ParsedCertificate(
                der, tbs, outerAlg, signatureValue, issuer, subject, spki, notBefore, notAfter,
                skiValue, akiValue, isCa, pathLen, eku, san, nameConstraints, keyUsage, deferred
            )
        }

        private fun readBoolean(tlv: Tlv): Boolean {
            if (tlv.length != 1) throw DerException("bad BOOLEAN")
            return when (tlv.buf[tlv.start].toInt() and 0xFF) {
                0xFF -> true
                0x00 -> false
                else -> throw DerException("bad BOOLEAN")
            }
        }

        /** webpki reads pathLenConstraint as a u8. */
        private fun readSmallUnsigned(tlv: Tlv): Int {
            val b = tlv.value()
            return when {
                b.size == 1 && b[0] >= 0 -> b[0].toInt()
                b.size == 2 && b[0].toInt() == 0 && b[1] < 0 -> b[1].toInt() and 0xFF
                else -> throw DerException("pathLenConstraint is not in 0..255")
            }
        }

        private fun readAkiKeyId(value: ByteArray): ByteArray? {
            val r = DerReader.single(value, DerReader.SEQUENCE).reader()
            val keyId = r.readOptional(0x80)?.value()
            r.readOptional(0xA1)
            r.readOptional(0x82)
            r.expectEnd()
            return keyId
        }

        private fun readGeneralNames(r: DerReader): List<GeneralName> {
            val out = ArrayList<GeneralName>()
            while (!r.atEnd()) out.add(GeneralName.parse(r.read()))
            return out
        }

        private fun readNameConstraints(value: ByteArray): NameConstraints {
            val r = DerReader.single(value, DerReader.SEQUENCE).reader()
            val permitted = r.readOptional(0xA0)?.let { readSubtrees(it.reader()) }
            val excluded = r.readOptional(0xA1)?.let { readSubtrees(it.reader()) }
            r.expectEnd()
            return NameConstraints(permitted, excluded)
        }

        /** RFC 5280 says minimum is 0 and maximum is absent, so DER has only the base. */
        private fun readSubtrees(r: DerReader): List<GeneralName> {
            val out = ArrayList<GeneralName>()
            while (!r.atEnd()) {
                val subtree = r.read(DerReader.SEQUENCE).reader()
                out.add(GeneralName.parse(subtree.read()))
                subtree.expectEnd()
            }
            return out
        }

        private fun readKeyUsage(value: ByteArray): Int {
            val bits = DerReader.single(value, DerReader.BIT_STRING)
            if (bits.length < 1 || bits.length > 3) throw DerException("bad keyUsage")
            var v = 0
            // Bit 0 is the most significant bit of the first content byte.
            for (i in 1 until bits.length) {
                val b = bits.buf[bits.start + i].toInt() and 0xFF
                for (j in 0 until 8) if (b and (0x80 ushr j) != 0) v = v or (1 shl ((i - 1) * 8 + j))
            }
            return v
        }

        /** Reads UTCTime or GeneralizedTime in the RFC 5280 form, as Unix seconds. */
        private fun readTime(tlv: Tlv): Long {
            val s = tlv.value()
            val year: Int
            var i: Int
            when (tlv.tag) {
                DerReader.UTC_TIME -> {
                    if (s.size != 13) throw DerException("bad UTCTime")
                    val yy = digits(s, 0, 2)
                    year = if (yy >= 50) 1900 + yy else 2000 + yy
                    i = 2
                }
                DerReader.GENERALIZED_TIME -> {
                    if (s.size != 15) throw DerException("bad GeneralizedTime")
                    year = digits(s, 0, 4)
                    i = 4
                }
                else -> throw DerException("bad time tag")
            }
            val month = digits(s, i, 2); i += 2
            val day = digits(s, i, 2); i += 2
            val hour = digits(s, i, 2); i += 2
            val minute = digits(s, i, 2); i += 2
            val second = digits(s, i, 2); i += 2
            if (s[i] != 'Z'.code.toByte()) throw DerException("time is not UTC")
            if (month !in 1..12 || day < 1 || day > daysInMonth(year, month)) throw DerException("bad date")
            if (hour > 23 || minute > 59 || second > 59) throw DerException("bad time")
            return daysFromCivil(year, month, day) * 86400L + hour * 3600L + minute * 60L + second
        }

        private fun digits(s: ByteArray, start: Int, count: Int): Int {
            var v = 0
            for (k in start until start + count) {
                val d = s[k] - '0'.code.toByte()
                if (d !in 0..9) throw DerException("bad digit in time")
                v = v * 10 + d
            }
            return v
        }

        private fun daysInMonth(year: Int, month: Int): Int = when (month) {
            2 -> if ((year % 4 == 0 && year % 100 != 0) || year % 400 == 0) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

        /** Days since 1970-01-01 (Howard Hinnant's algorithm). java.time needs API 26. */
        private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
            val y = if (month <= 2) year - 1 else year
            val era = (if (y >= 0) y else y - 399) / 400
            val yoe = y - era * 400
            val mp = (month + 9) % 12
            val doy = (153 * mp + 2) / 5 + day - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            return era * 146097L + doe - 719468L
        }
    }
}
