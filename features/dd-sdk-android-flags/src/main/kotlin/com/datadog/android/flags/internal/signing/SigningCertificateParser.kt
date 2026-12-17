/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import java.util.Locale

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

    /** The extensions that the profile reads. A critical extension that is not in this set is a reject. */
    val KNOWN: Set<String> = setOf(
        BASIC_CONSTRAINTS,
        KEY_USAGE,
        EXTENDED_KEY_USAGE,
        SUBJECT_KEY_ID,
        AUTHORITY_KEY_ID,
        SUBJECT_ALT_NAME,
        NAME_CONSTRAINTS
    )

    /** Policy mappings, policy constraints and inhibitAnyPolicy. The profile does not allow them. */
    val FORBIDDEN: Set<String> = setOf("551d21", "551d24", "551d36")
}

/** One extension. [node] is the DER of [value], or null if [value] is not valid DER. */
internal class CertificateExtension(
    val oid: String,
    val critical: Boolean,
    val value: ByteArray,
    val node: SigningDer?
)

/** A decoded [extension]. [value] is null if the extension does not have the form of the profile. */
internal class Decoded<T : Any>(val extension: CertificateExtension, val value: T?)

/** A basicConstraints value: cA (DER omits the default FALSE) and the path length, or null without one. */
internal class BasicConstraints(val isCa: Boolean, val pathLength: Long?)

/**
 * The dNSName subtrees of a nameConstraints, as webpki reads them. [permitted] is null when there is no permitted
 * dNSName subtree. A subtree of another name type does not constrain a DNS name.
 */
internal class NameConstraints(val permitted: List<String>?, val excluded: List<String>)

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
    /** The SAN dNSNames, lowercased. Entries of another name type are not read. */
    val subjectAltNames: Decoded<List<String>>?,
    /** The dNSName subtrees of the nameConstraints, lowercased. */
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
        val certificate = SigningDer.read(bytes, checkTimes = !anchor, lenientIntegers = true).sequence()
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
        val critical = count == MAX_EXTENSION_FIELDS
        if (critical) encoding(fields[EXTENSION_CRITICAL].encodedEquals(TRUE))
        val value = fields[count - 1].value()
        val oid = fields[EXTENSION_ID].valueHex()
        // libdd-rc does not read the time form inside an extension value. As in webpki, pathLen is the one INTEGER in
        // an extension that must be in shortest form; libdd-rc does not read the INTEGERs of the other extensions.
        val valueNode = try {
            SigningDer.read(value, checkTimes = false, lenientIntegers = oid != ExtensionOid.BASIC_CONSTRAINTS)
        } catch (_: SigningCheckException) {
            null
        }
        return CertificateExtension(oid, critical, value, valueNode)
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

    private fun encoding(condition: Boolean) = SigningRule.CERTIFICATE_ENCODING.enforce(condition)
}

/** Decodes each extension type of the profile once, for [SigningCertificateParser]. */
private object ExtensionDecoder {

    private val TRUE = SigningBytes.fromHex("0101ff")

    // Context-specific tags of the profile (X.690 §8.1.2.2, class bits 0x80), as RFC 5280 defines them.
    private const val DNS_NAME_TAG = 0x82
    private const val PERMITTED_SUBTREES_TAG = 0xa0
    private const val EXCLUDED_SUBTREES_TAG = 0xa1

    private const val BYTE_MASK = 0xff
    private const val MAX_ASCII = 0x7f
    private const val MAX_DNS_NAME_LENGTH = 253
    private const val WILDCARD_PREFIX = "*."

    // A DNS label as webpki reads it, lowercased: 1 to 63 letters, digits, hyphens and `_`, with no hyphen first or
    // last. Compiled on the first name check, not when the class loads.
    private val DNS_LABEL by lazy {
        Regex("[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?")
    }

    fun decode(extensions: List<CertificateExtension>): CertificateExtensions = CertificateExtensions(
        all = extensions,
        subjectKeyId = last(extensions, ExtensionOid.SUBJECT_KEY_ID)?.node
            ?.let { if (it.tag == DerTag.OCTET_STRING) it.value() else null },
        authorityKeyId = last(extensions, ExtensionOid.AUTHORITY_KEY_ID)?.let { LenientAuthorityKeyId.read(it.value) },
        basicConstraints = decoded(extensions, ExtensionOid.BASIC_CONSTRAINTS) { basicConstraints(it) },
        keyUsage = last(extensions, ExtensionOid.KEY_USAGE),
        extendedKeyUsage = decoded(extensions, ExtensionOid.EXTENDED_KEY_USAGE) { extendedKeyUsages(it) },
        subjectAltNames = decoded(extensions, ExtensionOid.SUBJECT_ALT_NAME) { dnsNames(it) },
        nameConstraints = decoded(extensions, ExtensionOid.NAME_CONSTRAINTS) { nameConstraints(it) }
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

    private fun basicConstraints(node: SigningDer): BasicConstraints {
        form(node.tag == DerTag.SEQUENCE && node.children.size <= 2)
        val fields = node.children.toMutableList()
        val isCa = fields.firstOrNull()?.tag == DerTag.BOOLEAN
        if (isCa) {
            form(fields.removeAt(0).encodedEquals(TRUE))
        }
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

    /** At least one name. Each dNSName entry is in the DNS syntax; entries of another name type are not read. */
    private fun dnsNames(node: SigningDer): List<String> {
        form(node.tag == DerTag.SEQUENCE && node.children.isNotEmpty())
        return node.children.filter { it.tag == DNS_NAME_TAG }.map { dnsName(it.value(), constraint = false) }
    }

    /**
     * The dNSName subtrees, as webpki reads them: permitted and excluded subtrees can both be present, a subtree
     * with a minimum or a maximum is not valid, and a subtree of another name type is not read.
     */
    private fun nameConstraints(node: SigningDer): NameConstraints {
        form(
            node.tag == DerTag.SEQUENCE &&
                node.children.all { it.tag == PERMITTED_SUBTREES_TAG || it.tag == EXCLUDED_SUBTREES_TAG }
        )
        var permitted: List<String>? = null
        val excluded = mutableListOf<String>()
        node.children.forEach { part ->
            val names = part.children.mapNotNull { subtree ->
                form(subtree.tag == DerTag.SEQUENCE && subtree.children.size == 1)
                val base = subtree.children[0]
                if (base.tag == DNS_NAME_TAG) dnsName(base.value(), constraint = true) else null
            }
            if (part.tag == PERMITTED_SUBTREES_TAG) {
                if (names.isNotEmpty()) permitted = permitted.orEmpty() + names
            } else {
                excluded += names
            }
        }
        return NameConstraints(permitted, excluded)
    }

    /**
     * An IA5String dNSName as webpki reads it, lowercased for the ASCII case-insensitive match: at most 253 ASCII
     * bytes, and labels in the [DNS_LABEL] syntax separated by dots. A leaf SAN entry can start with a `*` label. A
     * [constraint] subtree cannot, but it can be empty (every name) or start with a dot (the names below it).
     */
    private fun dnsName(value: ByteArray, constraint: Boolean): String {
        @Suppress("UnsafeThirdPartyFunctionCall") // ByteArray.all only reads the array; the predicate cannot throw.
        form(value.size <= MAX_DNS_NAME_LENGTH && value.all { it.toInt() and BYTE_MASK <= MAX_ASCII })
        val name = value.toString(Charsets.US_ASCII).lowercase(Locale.US)
        val labels = when {
            constraint && name.isEmpty() -> return name
            constraint -> name.removePrefix(".")
            else -> name.removePrefix(WILDCARD_PREFIX)
        }
        form(labels.split('.').all { it.matches(DNS_LABEL) })
        return name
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
 * The AKI keyIdentifier as libdd-rc reads it (through x509-parser): a SEQUENCE that starts with `[0]`. It reads a
 * header with a length of up to 3 octets and no zero first octet. It ignores the fields and bytes after `[0]`
 * (authorityCertIssuer, authorityCertSerialNumber, other data), so the AKI value has no other DER rule. It reads
 * through the bounds-checked [DerCursor].
 */
private object LenientAuthorityKeyId {

    private const val KEY_ID_TAG = 0x80
    private const val LENIENT_LENGTH_OCTETS = 3

    /** The keyIdentifier of an AKI [value], or null. */
    fun read(value: ByteArray): ByteArray? {
        val sequence = content(value, 0, value.size, DerTag.SEQUENCE)
        val keyId = sequence?.let { content(value, it.first, it.last + 1, KEY_ID_TAG) }
        return keyId?.let { SigningBytes.slice(value, it.first, it.last + 1) }
    }

    /** The content range of the TLV with [tag] at [offset] inside [limit], or null. */
    private fun content(bytes: ByteArray, offset: Int, limit: Int, tag: Int): IntRange? = try {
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
