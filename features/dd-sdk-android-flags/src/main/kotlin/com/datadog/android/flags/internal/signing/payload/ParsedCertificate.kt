/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/**
 * A certificate, in two layers, as in libdd-rc.
 *
 * 1. **Load** ([parse], libdd-rc `rc_crypto::Certificate::from_der`, which uses x509-parser).
 *    A certificate that does not load never enters the cache. It needs the X.509 structure,
 *    an SKI and an AKI keyIdentifier of 16 to 64 bytes, a serial of 1 to 20 bytes, and times
 *    that `jiff` can hold. Lengths can be in a non-minimal long form. The first SKI and the
 *    first AKI win. Trailing bytes inside the SKI, AKI and keyUsage values are ignored.
 * 2. **Check** (webpki `Cert::from_der` and `verify_for_usage`). The stricter rules give a
 *    `ChainVerify` error only when the certificate is in a chain. [deferredError] keeps the
 *    first webpki `Cert::from_der` error. The extension values are parsed when webpki
 *    parses them (see [SignedPayloadVerifier]).
 */
internal class ParsedCertificate private constructor(
    val der: ByteArray,
    /** The signed TBSCertificate (full TLV). */
    val tbs: Tlv,
    /** The outer signature AlgorithmIdentifier. Its value selects the algorithm. */
    val signatureAlgorithm: Tlv,
    val signatureValue: ByteArray,
    val issuer: Tlv,
    val subject: Tlv,
    /** The SubjectPublicKeyInfo TLV. webpki parses it when it checks a signature. */
    val spki: Tlv,
    /** The subjectPublicKey bits. libdd-rc uses only these for the payload signature. */
    val key: ByteArray,
    /** The validity SEQUENCE. webpki parses it at check time. */
    val validity: Tlv,
    val ski: ByteArray,
    val aki: ByteArray,
    /** The extension values (OCTET STRING contents) that webpki parses at check time. */
    val basicConstraints: Tlv?,
    val eku: Tlv?,
    val subjectAltName: Tlv?,
    val nameConstraints: Tlv?,
    /** The first webpki `Cert::from_der` error, or null. */
    val deferredError: RejectKind?
) {
    val skiHex: String = ski.toHex()
    val akiHex: String = aki.toHex()

    companion object {
        const val MIN_KEY_ID = 16
        const val MAX_KEY_ID = 64

        // id-ce (2.5.29) extension numbers.
        private const val SUBJECT_KEY_ID = 14
        private const val KEY_USAGE = 15
        private const val SUBJECT_ALT_NAME = 17
        private const val BASIC_CONSTRAINTS = 19
        private const val NAME_CONSTRAINTS = 30
        private const val CRL_DISTRIBUTION_POINTS = 31
        private const val AUTHORITY_KEY_ID = 35
        private const val EXT_KEY_USAGE = 37
        private val UNDERSTOOD =
            setOf(
                KEY_USAGE,
                SUBJECT_ALT_NAME,
                BASIC_CONSTRAINTS,
                NAME_CONSTRAINTS,
                CRL_DISTRIBUTION_POINTS,
                EXT_KEY_USAGE
            )

        // 1.3.6.1.4.1.11129.2.4.2, the SCT list. webpki understands it.
        private val SCT_LIST = byteArrayOf(0x2B, 0x06, 0x01, 0x04, 0x01, 0xD6.toByte(), 0x79, 0x02, 0x04, 0x02)

        /** The largest time that `jiff::Timestamp` holds: 9999-12-30T22:00:00Z. */
        private const val JIFF_MAX = 253_402_207_200L

        /** Loads a certificate. Returns null if libdd-rc cannot load it. */
        fun parse(der: ByteArray): ParsedCertificate? = try {
            load(der)
        } catch (e: DerException) {
            null
        } catch (e: RuntimeException) {
            // Not expected. Fail closed if a parser bug throws on hostile input.
            null
        }

        /** The id-ce extension number of [oid], or -1. */
        private fun idCe(oid: Tlv): Int =
            if (oid.length == 3 && oid.buf[oid.start] == 0x55.toByte() && oid.buf[oid.start + 1] == 0x1D.toByte()) {
                (oid.buf[oid.start + 2].toInt() and 0xFF).takeIf { it < 64 } ?: -1
            } else {
                -1
            }

        private fun understood(oid: Tlv): Boolean = idCe(oid) in UNDERSTOOD || oid.valueEquals(SCT_LIST)

        private fun load(der: ByteArray): ParsedCertificate? {
            var deferred: RejectKind? = null
            fun defer(kind: RejectKind) {
                if (deferred == null) deferred = kind
            }

            val c = DerReader.single(der, DerReader.SEQUENCE, lenient = true).lreader()
            if (!strictSkeleton(der)) defer(RejectKind.CERT_MALFORMED)
            val tbs = c.read(DerReader.SEQUENCE)
            val outerAlg = c.read(DerReader.SEQUENCE)
            val sigBits = c.read(DerReader.BIT_STRING)
            c.expectEnd()
            if (sigBits.length < 1 || der[sigBits.start].toInt() != 0) return null
            val signature = der.copyOfRange(sigBits.start + 1, sigBits.end)

            val t = tbs.lreader()
            val version = t.readOptional(0xA0)
            if (version == null) {
                defer(RejectKind.UNSUPPORTED)
            } else {
                val v = DerReader.single(version, DerReader.INTEGER, lenient = true)
                if (!(v.length == 1 && v.buf[v.start].toInt() == 2)) defer(RejectKind.UNSUPPORTED)
            }
            // rc_crypto `SerialNumber::new` asserts 1 to 20 bytes (libdd-rc panics there).
            val serial = t.read(DerReader.INTEGER)
            if (serial.length == 0 || serial.length > 20) return null
            val innerAlg = t.read(DerReader.SEQUENCE)
            if (!innerAlg.encodedEquals(outerAlg)) defer(RejectKind.CERT_MALFORMED)
            val issuer = t.read(DerReader.SEQUENCE)
            val validity = t.read(DerReader.SEQUENCE)
            val v = validity.lreader()
            repeat(2) { if (!loadTime(v.read())) return null }
            v.expectEnd()
            val subject = t.read(DerReader.SEQUENCE)
            val spki = t.read(DerReader.SEQUENCE)
            val s = spki.lreader()
            // x509-parser reads the key AlgorithmIdentifier loosely: tag number 16 (the
            // constructed bit is not checked), a universal primitive element, then an
            // optional parameter that must parse. Trailing bytes are ignored.
            val alg = s.read()
            if (alg.tag and 0xDF != DerReader.SEQUENCE and 0xDF) return null
            val a = alg.lreader()
            if (a.read().tag and 0xE0 != 0) return null
            if (!a.atEnd()) a.read()
            val keyBits = s.read(DerReader.BIT_STRING)
            if (keyBits.length < 1 || der[keyBits.start].toInt() != 0) return null
            val key = der.copyOfRange(keyBits.start + 1, keyBits.end)

            var ski: ByteArray? = null
            var aki: ByteArray? = null
            var basicConstraints: Tlv? = null
            var eku: Tlv? = null
            var san: Tlv? = null
            var nameConstraints: Tlv? = null

            // x509-parser reads issuerUniqueID and subjectUniqueID. webpki rejects them.
            for (tag in intArrayOf(0x81, 0x82)) {
                if (t.readOptional(tag) != null) defer(RejectKind.CERT_MALFORMED)
            }
            t.readOptional(0xA3)?.let { wrapper ->
                val exts = DerReader.single(wrapper, DerReader.SEQUENCE, lenient = true).lreader()
                // The webpki extensions seen, to find duplicates.
                var seen = 0L
                while (!exts.atEnd()) {
                    val e = exts.read(DerReader.SEQUENCE).lreader()
                    val oid = e.read(DerReader.OID)
                    val critical = e.readOptional(DerReader.BOOLEAN)?.let { DerReader.boolean(it) } ?: false
                    val value = e.read(DerReader.OCTET_STRING)
                    e.expectEnd()

                    val id = idCe(oid)
                    val isUnderstood = understood(oid)
                    if (isUnderstood && id >= 0) {
                        if (seen and (1L shl id) != 0L) defer(RejectKind.CERT_MALFORMED)
                        seen = seen or (1L shl id)
                    }
                    when (id) {
                        SUBJECT_KEY_ID -> if (ski == null) ski = value.lreader().read(DerReader.OCTET_STRING).value()
                        AUTHORITY_KEY_ID -> if (aki == null) {
                            val r = value.lreader().read(DerReader.SEQUENCE).lreader()
                            aki = r.readOptional(0x80)?.value() ?: ByteArray(0)
                        }
                        BASIC_CONSTRAINTS -> basicConstraints = value
                        EXT_KEY_USAGE -> eku = value
                        SUBJECT_ALT_NAME -> san = value
                        NAME_CONSTRAINTS -> nameConstraints = value
                        CRL_DISTRIBUTION_POINTS -> if (!isSingle(
                                value,
                                DerReader.SEQUENCE
                            )
                        ) {
                            defer(RejectKind.CERT_MALFORMED)
                        }
                    }
                    if (critical && !isUnderstood) defer(RejectKind.UNSUPPORTED)
                }
            }
            t.expectEnd()

            val skiValue = ski ?: return null
            val akiValue = aki ?: return null
            if (skiValue.size !in MIN_KEY_ID..MAX_KEY_ID || akiValue.size !in MIN_KEY_ID..MAX_KEY_ID) return null
            return ParsedCertificate(
                der, tbs, outerAlg, signature, issuer, subject, spki, key, validity, skiValue, akiValue,
                basicConstraints, eku, san, nameConstraints, deferred
            )
        }

        private fun isSingle(tlv: Tlv, tag: Int): Boolean = try {
            DerReader.single(tlv, tag)
            true
        } catch (e: DerException) {
            false
        }

        /**
         * The TLV headers that webpki `Cert::from_der` reads, with its strict DER rules.
         * webpki does not look inside the names, the key and most extension values here.
         */
        private fun strictSkeleton(der: ByteArray): Boolean = try {
            val c = DerReader.single(der, DerReader.SEQUENCE).reader()
            val tbs = c.read(DerReader.SEQUENCE)
            c.read(DerReader.SEQUENCE)
            c.read(DerReader.BIT_STRING)
            c.expectEnd()
            val t = tbs.reader()
            t.readOptional(0xA0)?.let { DerReader.single(it, DerReader.INTEGER) }
            t.read(DerReader.INTEGER)
            repeat(5) { t.read(DerReader.SEQUENCE) }
            if (!t.atEnd()) {
                val e = t.read(0xA3)
                t.expectEnd()
                val l = DerReader.single(e, DerReader.SEQUENCE).reader()
                while (!l.atEnd()) {
                    val x = l.read(DerReader.SEQUENCE).reader()
                    val oid = x.read(DerReader.OID)
                    x.readOptional(DerReader.BOOLEAN)?.let { DerReader.boolean(it) }
                    val v = x.read(DerReader.OCTET_STRING)
                    x.expectEnd()
                    if (oid.valueEquals(SCT_LIST)) {
                        DerReader.single(v, DerReader.OCTET_STRING)
                    } else if (understood(oid) && idCe(oid) != KEY_USAGE) {
                        DerReader.single(v, DerReader.SEQUENCE)
                    }
                }
            }
            true
        } catch (e: DerException) {
            false
        }

        /**
         * The load rule for a time (x509-parser, then `jiff`). x509-parser also reads three
         * forms that webpki rejects later: UTCTime without seconds, UTCTime with an offset,
         * and GeneralizedTime with a fraction.
         */
        private fun loadTime(t: Tlv): Boolean {
            val v = t.value()
            val strict = try {
                time(t.tag, v)
            } catch (e: DerException) {
                null
            }
            if (strict != null) return strict <= JIFF_MAX
            // Rebuild the RFC 5280 form, then use the strict parser for the date checks.
            val rebuilt: ByteArray = when {
                t.tag == DerReader.UTC_TIME && v.size == 11 && v[10] == 'Z'.code.toByte() ->
                    v.copyOf(10) + byteArrayOf('0'.code.toByte(), '0'.code.toByte(), 'Z'.code.toByte())
                t.tag == DerReader.UTC_TIME && v.size == 17 &&
                    (v[12] == '+'.code.toByte() || v[12] == '-'.code.toByte()) &&
                    (13 until 17).all { v[it] in '0'.code.toByte()..'9'.code.toByte() } ->
                    v.copyOf(12) + byteArrayOf('Z'.code.toByte())
                t.tag == DerReader.GENERALIZED_TIME && v.size >= 17 && v[14] == '.'.code.toByte() &&
                    v.last() == 'Z'.code.toByte() &&
                    (15 until v.size - 1).all { v[it] in '0'.code.toByte()..'9'.code.toByte() } ->
                    v.copyOf(14) + byteArrayOf('Z'.code.toByte())
                else -> return false
            }
            return try {
                time(t.tag, rebuilt)
                true
            } catch (e: DerException) {
                false
            }
        }

        /** Reads UTCTime or GeneralizedTime in the RFC 5280 form, as Unix seconds. */
        fun time(tag: Int, s: ByteArray): Long {
            val year: Int
            val i: Int
            when {
                tag == DerReader.UTC_TIME && s.size == 13 -> {
                    val yy = digits(s, 0, 2)
                    year = if (yy >= 50) 1900 + yy else 2000 + yy
                    i = 2
                }
                tag == DerReader.GENERALIZED_TIME && s.size == 15 -> {
                    year = digits(s, 0, 4)
                    i = 4
                }
                else -> throw DerException("bad time")
            }
            val month = digits(s, i, 2)
            val day = digits(s, i + 2, 2)
            val hour = digits(s, i + 4, 2)
            val minute = digits(s, i + 6, 2)
            val second = digits(s, i + 8, 2)
            if (s[i + 10] != 'Z'.code.toByte()) throw DerException("time is not UTC")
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
