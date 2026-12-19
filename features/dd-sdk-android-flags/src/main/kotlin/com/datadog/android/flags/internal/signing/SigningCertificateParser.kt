/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

/** The field positions of an X.509 Certificate (RFC 5280 §4.1). */
internal object CertificateField {
    const val TBS_CERTIFICATE: Int = 0
    const val SIGNATURE_ALGORITHM: Int = 1
    const val SIGNATURE_VALUE: Int = 2
    const val COUNT: Int = 3
}

/**
 * The field positions of a v3 TBSCertificate with extensions (RFC 5280 §4.1). TBSCertificate ("to be signed") is
 * the part of a certificate that the issuer signs. The profile has no issuerUniqueID or subjectUniqueID.
 */
internal object TbsField {
    const val VERSION: Int = 0
    const val SERIAL_NUMBER: Int = 1
    const val SIGNATURE: Int = 2
    const val ISSUER: Int = 3
    const val VALIDITY: Int = 4
    const val SUBJECT: Int = 5
    const val SUBJECT_PUBLIC_KEY_INFO: Int = 6
    const val EXTENSIONS: Int = 7
    const val COUNT: Int = 8
}

/** The extension OIDs of the profile, as the hex of the OID content (without tag and length). */
internal object ExtensionOid {
    const val BASIC_CONSTRAINTS: String = "551d13"
    const val KEY_USAGE: String = "551d0f"
    const val EXTENDED_KEY_USAGE: String = "551d25"
    const val SUBJECT_KEY_ID: String = "551d0e"
    const val AUTHORITY_KEY_ID: String = "551d23"
    const val SUBJECT_ALT_NAME: String = "551d11"
    const val NAME_CONSTRAINTS: String = "551d1e"
    const val CRL_DISTRIBUTION_POINTS: String = "551d1f"

    /** The signed certificate timestamp list (RFC 6962, 1.3.6.1.4.1.11129.2.4.2). */
    const val SCT_LIST: String = "2b06010401d679020402"

    /**
     * The extensions whose value libdd-rc reads (webpki and rc-crypto), as strict DER. libdd-rc reads only the start
     * of the AKI, and only the outer header of a cRLDistributionPoints, so they are not in this set. The value of
     * another extension is not read: any bytes are accepted there.
     */
    val READ: Set<String> = setOf(
        SUBJECT_KEY_ID,
        KEY_USAGE,
        SUBJECT_ALT_NAME,
        BASIC_CONSTRAINTS,
        NAME_CONSTRAINTS,
        EXTENDED_KEY_USAGE,
        SCT_LIST
    )

    /**
     * The extensions that webpki accepts critical. Another critical extension is a reject, also a critical SKI or
     * AKI.
     */
    val UNDERSTOOD: Set<String> = setOf(
        KEY_USAGE,
        SUBJECT_ALT_NAME,
        BASIC_CONSTRAINTS,
        NAME_CONSTRAINTS,
        CRL_DISTRIBUTION_POINTS,
        EXTENDED_KEY_USAGE,
        SCT_LIST
    )

    /** Policy mappings, policy constraints and inhibitAnyPolicy. The profile does not allow them. */
    val FORBIDDEN: Set<String> = setOf("551d21", "551d24", "551d36")
}

/**
 * One extension. [node] is the DER of [value] for an extension in [ExtensionOid.READ], or null if libdd-rc does not
 * read it or [value] is not valid DER. [isReadable] is false if libdd-rc cannot read [value].
 */
internal class CertificateExtension(
    val oid: String,
    val critical: Boolean,
    val value: ByteArray,
    val node: SigningDer?,
    val isReadable: Boolean
)

/**
 * A decoded [extension]. [value] is null if the extension does not have the form of the profile. [isStrictDer] is
 * false if the value is not strict DER: that is a `certificate-encoding` reject, not the rule of the role.
 */
internal class Decoded<T : Any>(val extension: CertificateExtension, val value: T?, val isStrictDer: Boolean = true)

/** A basicConstraints value: cA (DER omits the default FALSE) and the path length, or null without one. */
internal class BasicConstraints(val isCa: Boolean, val pathLength: Long?)

/**
 * The extensions of a certificate, each type decoded once. For each type, the decoded field reads the last extension
 * of that type, as libdd-rc does. The verifier rejects a certificate with two extensions of one type before it reads
 * a decoded field.
 */
internal class CertificateExtensions(
    val all: List<CertificateExtension>,
    /** The SKI as libdd-rc reads it: the content of the last SKI that is an OCTET STRING, of any length. */
    val subjectKeyId: ByteArray?,
    /** The AKI keyIdentifier as libdd-rc reads it (see [LenientAuthorityKeyId]), of any length. */
    val authorityKeyId: ByteArray?,
    val basicConstraints: Decoded<BasicConstraints>?,
    val keyUsage: CertificateExtension?,
    /** The key purpose OIDs, as hex. */
    val extendedKeyUsage: Decoded<Set<String>>?,
    /** The DER of the SAN value. The verifier reads its entries where webpki reads them. */
    val subjectAltName: SigningDer?,
    val nameConstraints: Decoded<NameConstraints>?
) {
    /** True if there is an extension with [oid]. */
    fun has(oid: String): Boolean = all.any { it.oid == oid }
}

/**
 * A certificate that passed the encoding rules, with its [extensions] decoded once. It holds no profile decision:
 * the verifier applies the role rules to these fields.
 */
internal class ParsedCertificate(
    /** The DER of the TBSCertificate: the bytes that the issuer signed. */
    val tbs: ByteArray,
    /** The DER `ECDSA-Sig-Value` from the signatureValue BIT STRING. */
    val signature: ByteArray,
    val serial: ByteArray,
    val issuer: ByteArray,
    val subject: ByteArray,
    /** The DER SubjectPublicKeyInfo. */
    val spki: ByteArray,
    /** Unix seconds. A pinned root has no checked validity: then 0. */
    val notBefore: Long,
    /** Unix seconds, inclusive (RFC 5280 §4.1.2.5). A pinned root has no checked validity: then [Long.MAX_VALUE]. */
    val notAfter: Long,
    val extensions: CertificateExtensions
)

/** The result of [SigningCertificateParser.tryParse]. */
internal sealed class CertificateParse {
    class Parsed(val certificate: ParsedCertificate) : CertificateParse()
    class Failed(val rule: SigningRule) : CertificateParse()
}

/**
 * Parses one certificate of the restricted signing profile: the encoding rules (`certificate-size`,
 * `certificate-encoding`) of one ECDSA P-256 SHA-256 X.509 v3 certificate, then the extensions.
 *
 * Design note: the corpus (ffe-system-test-data) defines the verdicts, and libdd-rc is the canonical verifier. Where
 * libdd-rc reads a field more leniently than strict DER, this parser reads it in the same way, so all SDKs give the
 * same verdict:
 * - AKI: libdd-rc (through x509-parser) reads only the keyIdentifier `[0]` at the start of the AKI SEQUENCE. See
 *   [LenientAuthorityKeyId].
 * - SKI: to build the path, libdd-rc caches a certificate by the last SKI that is an OCTET STRING, of any length. The
 *   16 to 64 byte rule is a profile rule, which the verifier applies to a certificate on the path.
 *
 * The other fields follow strict DER ([SigningDer]). The decode of the extensions does not fail: a decoded field is
 * null when the extension does not have the profile form. The verifier then rejects it with the rule of the role, in
 * the corpus check order.
 */
internal object SigningCertificateParser {

    /** The largest certificate in the chain header. */
    const val MAX_CERTIFICATE_BYTES: Int = 4096

    private val VERSION_3 = SigningBytes.fromHex("a003020102")
    private val TRUE = SigningBytes.fromHex("0101ff")
    private val ECDSA_SHA256 = SigningBytes.fromHex("300a06082a8648ce3d040302")
    private val P256_SPKI_ALGORITHM = SigningBytes.fromHex("301306072a8648ce3d020106082a8648ce3d030107")

    // Validity is SEQUENCE { notBefore, notAfter }; SubjectPublicKeyInfo is SEQUENCE { algorithm, subjectPublicKey }.
    private const val VALIDITY_FIELDS = 2
    private const val SPKI_FIELDS = 2

    // The BIT STRING of an uncompressed point: no unused bits, 0x04, then x and y.
    private const val P256_POINT_BIT_STRING_BYTES = 66
    private const val UNCOMPRESSED_POINT: Byte = 4

    // An extension is SEQUENCE { extnID, critical BOOLEAN DEFAULT FALSE, extnValue }.
    private const val EXTENSION_ID = 0
    private const val EXTENSION_CRITICAL = 1
    private const val MIN_EXTENSION_FIELDS = 2
    private const val MAX_EXTENSION_FIELDS = 3

    // The [3] EXPLICIT wrapper of the extensions (X.690 §8.1.2.2, context-specific, constructed).
    private const val EXTENSIONS_TAG = 0xa3

    private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

    // The [0] EXPLICIT version wrapper, and the place of the validity after the serial in a TBSCertificate.
    private const val VERSION_TAG = 0xa0
    private const val CACHE_VALIDITY_OFFSET = 3

    private const val MAX_SERIAL_BYTES = 20
    private const val MIN_KEY_ID_BYTES = 16
    private const val MAX_KEY_ID_BYTES = 64
    private val KEY_ID_BYTES = MIN_KEY_ID_BYTES..MAX_KEY_ID_BYTES

    /** jiff `Timestamp::MAX`, 9999-12-30T22:00:00Z: libdd-rc rejects a later notAfter in a sent certificate. */
    private const val MAX_NOT_AFTER = 253_402_207_200L

    /** [parse], with the failure as a value. */
    fun tryParse(bytes: ByteArray, anchor: Boolean = false): CertificateParse = try {
        CertificateParse.Parsed(parse(bytes, anchor))
    } catch (exception: SigningCheckException) {
        CertificateParse.Failed(exception.rule)
    }

    /**
     * The certificate in [bytes]. A failure of the encoding rules throws [SigningCheckException]. With [anchor], the
     * validity is not checked, as webpki does not check the validity of a trust anchor.
     */
    fun parse(bytes: ByteArray, anchor: Boolean = false): ParsedCertificate {
        SigningRule.CERTIFICATE_SIZE.enforce(bytes.size in 1..MAX_CERTIFICATE_BYTES)
        val certificate = SigningDer.read(
            bytes,
            checkTimes = !anchor,
            lenientIntegers = true,
            lenientSets = true
        ).sequence()
        encoding(certificate.size == CertificateField.COUNT)
        val tbs = certificate[CertificateField.TBS_CERTIFICATE].sequence()
        encoding(
            tbs.size == TbsField.COUNT && tbs[TbsField.VERSION].encodedEquals(VERSION_3) &&
                tbs[TbsField.SERIAL_NUMBER].tag == DerTag.INTEGER
        )
        encoding(
            certificate[CertificateField.SIGNATURE_ALGORITHM].encodedEquals(ECDSA_SHA256) &&
                tbs[TbsField.SIGNATURE].encodedEquals(ECDSA_SHA256)
        )
        val signatureValue = certificate[CertificateField.SIGNATURE_VALUE]
        encoding(signatureValue.tag == DerTag.BIT_STRING && signatureValue.valueByte(0) == 0.toByte())
        validateName(tbs[TbsField.ISSUER])
        validateName(tbs[TbsField.SUBJECT])
        val (notBefore, notAfter) = validity(tbs[TbsField.VALIDITY], anchor)
        val spki = tbs[TbsField.SUBJECT_PUBLIC_KEY_INFO].sequence()
        encoding(spki.size == SPKI_FIELDS && spki[0].encodedEquals(P256_SPKI_ALGORITHM))
        val point = spki[1]
        encoding(
            point.tag == DerTag.BIT_STRING && point.valueSize == P256_POINT_BIT_STRING_BYTES &&
                point.valueByte(0) == 0.toByte() && point.valueByte(1) == UNCOMPRESSED_POINT
        )
        val extensionsField = tbs[TbsField.EXTENSIONS]
        encoding(extensionsField.tag == EXTENSIONS_TAG && extensionsField.children.size == 1)
        val extensions = extensionsField.children[0].sequence().map { extension(it) }
        val signature = signatureValue.value()
        return ParsedCertificate(
            tbs = certificate[CertificateField.TBS_CERTIFICATE].encoded(),
            signature = SigningBytes.slice(signature, 1, signature.size),
            serial = tbs[TbsField.SERIAL_NUMBER].value(),
            issuer = tbs[TbsField.ISSUER].encoded(),
            subject = tbs[TbsField.SUBJECT].encoded(),
            spki = tbs[TbsField.SUBJECT_PUBLIC_KEY_INFO].encoded(),
            notBefore = notBefore,
            notAfter = notAfter,
            extensions = ExtensionDecoder.decode(extensions)
        )
    }

    /** notBefore and notAfter in unix seconds. A pinned root has no checked validity: then 0 and [Long.MAX_VALUE]. */
    private fun validity(node: SigningDer, anchor: Boolean): Pair<Long, Long> {
        val validity = node.sequence()
        encoding(validity.size == VALIDITY_FIELDS)
        if (anchor) return 0L to Long.MAX_VALUE
        val notBefore = validity[0].time ?: SigningRule.CERTIFICATE_ENCODING.reject()
        val notAfter = validity[1].time ?: SigningRule.CERTIFICATE_ENCODING.reject()
        // notBefore can equal notAfter; both fit in a JavaScript number, as in the other SDKs.
        encoding(notBefore <= notAfter && notAfter <= MAX_SAFE_INTEGER)
        return notBefore to notAfter
    }

    private fun extension(node: SigningDer): CertificateExtension {
        val fields = node.sequence()
        val count = fields.size
        encoding(
            count in MIN_EXTENSION_FIELDS..MAX_EXTENSION_FIELDS && fields[EXTENSION_ID].tag == DerTag.OID &&
                fields[count - 1].tag == DerTag.OCTET_STRING
        )
        // webpki accepts an encoded critical FALSE, which DER leaves out.
        if (count == MAX_EXTENSION_FIELDS) encoding(fields[EXTENSION_CRITICAL].tag == DerTag.BOOLEAN)
        val critical = count == MAX_EXTENSION_FIELDS && fields[EXTENSION_CRITICAL].encodedEquals(TRUE)
        val value = fields[count - 1].value()
        val oid = fields[EXTENSION_ID].valueHex()
        // libdd-rc does not read the time form inside an extension value, and webpki does not read the INTEGERs or
        // the SET OF order inside a SAN entry or a nameConstraints base. The decoders read basicConstraints and the
        // EKU again as strict DER.
        val valueNode = if (oid in ExtensionOid.READ) {
            try {
                SigningDer.read(value, checkTimes = false, lenientIntegers = true, lenientSets = true)
            } catch (_: SigningCheckException) {
                null
            }
        } else {
            null
        }
        val readable = when (oid) {
            // webpki checks only that a cRLDistributionPoints value is one SEQUENCE: the inner bytes have no rule.
            ExtensionOid.CRL_DISTRIBUTION_POINTS ->
                TlvHeader.content(value, 0, value.size, DerTag.SEQUENCE)?.let { it.last + 1 == value.size } == true
            in ExtensionOid.READ -> valueNode != null
            else -> true
        }
        return CertificateExtension(oid, critical, value, valueNode, readable)
    }

    private fun validateName(name: SigningDer) {
        name.sequence().forEach { rdn ->
            encoding(rdn.tag == DerTag.SET && rdn.children.isNotEmpty())
            rdn.children.forEach { attribute ->
                val pair = attribute.sequence()
                encoding(pair.size == 2 && pair[0].tag == DerTag.OID)
            }
        }
    }

    /**
     * The SKI under which libdd-rc caches a sent certificate, or null when it has no SKI and AKI keyIdentifier of 16
     * to 64 bytes. It throws [SigningCheckException] when the certificate fails the read that libdd-rc applies to
     * every sent certificate (x509-parser and rc-crypto `Certificate::from_der`): strict DER (an SDK-only rule), the
     * serial size (`certificate-serial`), each extension at most once, a keyUsage BIT STRING and a GeneralizedTime
     * notAfter of at most [MAX_NOT_AFTER] (`certificate-encoding`). The other profile rules apply only on the path.
     * The reference is `cache_identifier` of the corpus.
     */
    fun cacheKeyId(bytes: ByteArray): ByteArray? {
        SigningRule.CERTIFICATE_SIZE.enforce(bytes.size in 1..MAX_CERTIFICATE_BYTES)
        val root = SigningDer.read(bytes, checkTimes = false, lenientIntegers = true, lenientSets = true)
        val fields = root.children.firstOrNull()?.children.orEmpty()
        // The version field is optional before libdd-rc reads the serial.
        val offset = if (fields.firstOrNull()?.tag == VERSION_TAG) 1 else 0
        encoding(
            root.tag == DerTag.SEQUENCE && root.children.size == CertificateField.COUNT &&
                fields.size > offset + CACHE_VALIDITY_OFFSET
        )
        val serial = fields[offset]
        SigningRule.CERTIFICATE_SERIAL.enforce(serial.tag == DerTag.INTEGER && serial.valueSize in 1..MAX_SERIAL_BYTES)
        cacheNotAfter(fields[offset + CACHE_VALIDITY_OFFSET])
        val values = fields.lastOrNull()?.let { cacheExtensions(it) } ?: return null
        values[ExtensionOid.KEY_USAGE]?.let { encoding(strict(it)?.tag == DerTag.BIT_STRING) }
        val subject = values[ExtensionOid.SUBJECT_KEY_ID]?.let { strict(it) }
        val authority = values[ExtensionOid.AUTHORITY_KEY_ID]?.let { LenientAuthorityKeyId.read(it) }
        val cached = subject?.tag == DerTag.OCTET_STRING && subject.valueSize in KEY_ID_BYTES &&
            authority != null && authority.size in KEY_ID_BYTES
        return if (cached) subject.value() else null
    }

    /** A GeneralizedTime notAfter is at most [MAX_NOT_AFTER]: jiff, which libdd-rc uses, cannot hold a later time. */
    private fun cacheNotAfter(validity: SigningDer) {
        val notAfter = validity.children.getOrNull(1)
        if (validity.tag == DerTag.SEQUENCE && validity.children.size == VALIDITY_FIELDS &&
            notAfter?.tag == DerTag.GENERALIZED_TIME
        ) {
            val seconds = DerTime.generalizedTime(notAfter.value().toString(Charsets.US_ASCII))
            encoding(seconds == null || seconds <= MAX_NOT_AFTER)
        }
    }

    /**
     * The extension values in [field] by OID, as x509-parser reads them, or null when [field] is not the extensions
     * field. Each extension is at most once.
     */
    private fun cacheExtensions(field: SigningDer): Map<String, ByteArray>? {
        if (field.tag != EXTENSIONS_TAG || field.children.size != 1) return null
        val values = mutableMapOf<String, ByteArray>()
        field.children[0].children.forEach { item ->
            val parts = item.children
            val value = parts.lastOrNull()
            encoding(
                item.tag == DerTag.SEQUENCE && parts.size >= MIN_EXTENSION_FIELDS &&
                    parts[EXTENSION_ID].tag == DerTag.OID && value?.tag == DerTag.OCTET_STRING
            )
            val oid = parts[EXTENSION_ID].valueHex()
            encoding(oid !in values)
            values[oid] = value?.value() ?: SigningRule.CERTIFICATE_ENCODING.reject()
        }
        return values
    }

    /** The strict DER of [value], or null. */
    private fun strict(value: ByteArray): SigningDer? = try {
        SigningDer.read(value)
    } catch (_: SigningCheckException) {
        null
    }

    private fun encoding(condition: Boolean) = SigningRule.CERTIFICATE_ENCODING.enforce(condition)
}

/** Decodes each extension type of the profile once, for [SigningCertificateParser]. */
private object ExtensionDecoder {

    private const val BYTE_MASK = 0xff
    private const val TRUE: Byte = -1 // 0xFF

    fun decode(extensions: List<CertificateExtension>): CertificateExtensions = CertificateExtensions(
        all = extensions,
        subjectKeyId = last(extensions, ExtensionOid.SUBJECT_KEY_ID)?.node
            ?.let { if (it.tag == DerTag.OCTET_STRING) it.value() else null },
        authorityKeyId = last(extensions, ExtensionOid.AUTHORITY_KEY_ID)?.let { LenientAuthorityKeyId.read(it.value) },
        basicConstraints = strictDecoded(extensions, ExtensionOid.BASIC_CONSTRAINTS) { basicConstraints(it) },
        keyUsage = last(extensions, ExtensionOid.KEY_USAGE),
        extendedKeyUsage = strictDecoded(extensions, ExtensionOid.EXTENDED_KEY_USAGE) { extendedKeyUsages(it) },
        subjectAltName = last(extensions, ExtensionOid.SUBJECT_ALT_NAME)?.node,
        nameConstraints = decoded(extensions, ExtensionOid.NAME_CONSTRAINTS) { NameConstraints.read(it) }
    )

    private fun last(extensions: List<CertificateExtension>, oid: String): CertificateExtension? =
        extensions.lastOrNull { it.oid == oid }

    /** The last extension with [oid], decoded with [decode]. A failure of [decode] gives a null value. */
    private fun <T : Any> decoded(
        extensions: List<CertificateExtension>,
        oid: String,
        decode: (SigningDer) -> T
    ): Decoded<T>? = last(extensions, oid)?.let { extension ->
        val value = try {
            extension.node?.let(decode)
        } catch (_: SigningCheckException) {
            null
        }
        Decoded(extension, value)
    }

    /**
     * The last extension with [oid], read again as strict DER and decoded with [decode]. webpki reads basicConstraints
     * and the EKU as strict DER, so a nonminimal pathLen is a `certificate-encoding` reject.
     */
    private fun <T : Any> strictDecoded(
        extensions: List<CertificateExtension>,
        oid: String,
        decode: (SigningDer) -> T
    ): Decoded<T>? = last(extensions, oid)?.let { extension ->
        val node = try {
            SigningDer.read(extension.value)
        } catch (_: SigningCheckException) {
            return@let Decoded(extension, null, isStrictDer = false)
        }
        val value = try {
            decode(node)
        } catch (_: SigningCheckException) {
            null
        }
        Decoded(extension, value)
    }

    private fun basicConstraints(node: SigningDer): BasicConstraints {
        form(node.tag == DerTag.SEQUENCE && node.children.size <= 2)
        val fields = node.children.toMutableList()
        // DER leaves out the default FALSE, but webpki accepts it encoded.
        val isCa = fields.firstOrNull()?.tag == DerTag.BOOLEAN && fields.removeAt(0).valueByte(0) == TRUE
        val pathLength = fields.firstOrNull()?.let { length ->
            form(fields.size == 1 && length.tag == DerTag.INTEGER && length.valueByte(0) >= 0)
            pathLength(length.value())
        }
        return BasicConstraints(isCa, pathLength)
    }

    private fun extendedKeyUsages(node: SigningDer): Set<String> {
        form(node.tag == DerTag.SEQUENCE && node.children.isNotEmpty())
        return node.children.map {
            form(it.tag == DerTag.OID)
            it.valueHex()
        }.toSet()
    }

    /** A non-negative minimal DER INTEGER, saturated at [Long.MAX_VALUE] above 255; it never overflows. */
    private fun pathLength(value: ByteArray): Long {
        var start = 0
        while (start < value.size && value[start] == 0.toByte()) start++
        return when (value.size - start) {
            0 -> 0L
            1 -> (value[start].toInt() and BYTE_MASK).toLong()
            else -> Long.MAX_VALUE
        }
    }

    /** A form check. [decoded] catches the failure, and the verifier gives the rule of the role. */
    private fun form(condition: Boolean) = SigningRule.CERTIFICATE_ENCODING.enforce(condition)
}

/**
 * The AKI keyIdentifier as libdd-rc reads it (through x509-parser): a SEQUENCE that starts with `[0]`. It ignores the
 * fields and bytes after `[0]` (authorityCertIssuer, authorityCertSerialNumber, other data), so the AKI value has no
 * other DER rule.
 */
private object LenientAuthorityKeyId {

    private const val KEY_ID_TAG = 0x80

    /** The keyIdentifier of an AKI [value], or null. */
    fun read(value: ByteArray): ByteArray? {
        val sequence = TlvHeader.content(value, 0, value.size, DerTag.SEQUENCE)
        val keyId = sequence?.let { TlvHeader.content(value, it.first, it.last + 1, KEY_ID_TAG) }
        return keyId?.let { SigningBytes.slice(value, it.first, it.last + 1) }
    }
}

/**
 * One TLV header as x509-parser and webpki read it when they do not read the value: a length of up to 3 octets in
 * the shortest form, and no rule for the content. It reads through the bounds-checked [DerCursor].
 */
private object TlvHeader {

    private const val LENIENT_LENGTH_OCTETS = 3

    /** The content range of the TLV with [tag] at [offset] inside [limit], or null. */
    fun content(bytes: ByteArray, offset: Int, limit: Int, tag: Int): IntRange? = try {
        val cursor = DerCursor(bytes, offset, limit)
        val matches = cursor.readByte() == tag
        val length = length(cursor)
        if (matches && length != null &&
            length <= cursor.remaining
        ) {
            cursor.offset until cursor.offset + length
        } else {
            null
        }
    } catch (_: SigningCheckException) {
        null
    }

    /** A definite length of up to 3 octets with no zero first octet, or null. */
    private fun length(cursor: DerCursor): Int? {
        val first = cursor.readByte()
        if (first and DerTag.LONG_FORM_BIT == 0) return first
        val count = first and DerTag.LENGTH_COUNT_MASK
        var valid = count in 1..LENIENT_LENGTH_OCTETS
        var length = 0
        repeat(if (valid) count else 0) { index ->
            val octet = cursor.readByte()
            valid = valid && (index > 0 || octet != 0)
            length = (length shl Byte.SIZE_BITS) or octet
        }
        return if (valid && length >= DerTag.LONG_FORM_BIT) length else null
    }
}
