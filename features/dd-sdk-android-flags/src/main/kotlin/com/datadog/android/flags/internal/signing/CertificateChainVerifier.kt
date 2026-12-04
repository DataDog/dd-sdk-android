/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import okio.ByteString.Companion.decodeBase64
import java.security.Provider
import java.security.PublicKey
import java.util.Locale

/** The cross-SDK reason of a chain failure. [code] has the same value on iOS and the browser. */
internal enum class SigningFailureReason(val code: String) {
    UNAVAILABLE_CRYPTO("unavailable-crypto"),
    MISSING_ANCHOR("missing-anchor"),
    INVALID_CERTIFICATE("invalid-certificate"),
    INVALID_PROOF("invalid-proof"),
    EXPIRED_PROOF("expired-proof"),
    UNSUPPORTED_SITE("unsupported-site")
}

/** The result of [CertificateChainVerifier.verifyChain]. */
internal sealed class ChainResult {

    /**
     * [leafPublicKey] verifies the response signature. [anchorId] identifies the pinned root that validated the
     * chain, in the form of the `x-dd-feature-flags-signing` request header (see [signingAnchor]).
     */
    class Verified(val leafPublicKey: PublicKey, val anchorId: String) : ChainResult()

    /**
     * [rule] is the rule code of the first rule that failed, as the ffe-system-test-data corpus names it, for logs
     * and telemetry only.
     */
    class Rejected(val reason: SigningFailureReason, val rule: String) : ChainResult()
}

/**
 * The X.509 chain rules of FFE response signing (the ffe-v1 profile with the RC certificate profile). The checks
 * run in the order of the corpus reference verifier, so that the first failed rule is the corpus rule code.
 *
 * The pinned roots never enter a system trust store or path builder. The verifier keeps no state between calls.
 *
 * @param providerName the JCA provider for every key and signature (see [SigningProvider])
 */
@Suppress("TooManyFunctions") // One function for each step of the profile.
internal class CertificateChainVerifier(
    private val providerName: String = SigningProvider.defaultName
) {

    /**
     * Verifies [leaf] and [intermediates] (DER; index 0 issued the leaf) under the pinned roots of the flags
     * [endpoint]. [now] is the device clock, and [created] and [expires] are the proof window of the signature,
     * all in unix seconds. Each certificate validity must contain both.
     */
    fun verifyChain(
        leaf: ByteArray,
        intermediates: List<ByteArray>,
        endpoint: String,
        now: Long,
        created: Long,
        expires: Long
    ): ChainResult {
        val environment = ResponseSigningTrustRoots.environment(endpoint)
            ?: return ChainResult.Rejected(SigningFailureReason.UNSUPPORTED_SITE, UNSUPPORTED_SITE)
        return verifyChain(leaf, intermediates, environment, now, created, expires)
    }

    /** [verifyChain] under the roots and the leaf host of [environment]. */
    @Suppress("LongParameterList") // The chain, its trust and the clock of one verification.
    fun verifyChain(
        leaf: ByteArray,
        intermediates: List<ByteArray>,
        environment: ResponseSigningEnvironment,
        now: Long,
        created: Long,
        expires: Long
    ): ChainResult = try {
        signingCheck(intermediates.size in 1..MAX_INTERMEDIATES, CHAIN_COUNT)
        val provider = SigningProvider.get(providerName)
        val roots = environment.roots.mapNotNull { it.decodeBase64()?.toByteArray() }
        signingCheck(roots.isNotEmpty(), MISSING_ANCHOR)
        val window = Window(now, created, expires)
        val host = environment.leafHost.lowercase(Locale.US)
        // A backup root can follow the current one. The first root that verifies the chain wins. Else report the
        // first failure that is not chain-root, and chain-root only when every root gives it. With one root, this
        // is that root's failure. With several roots, the reported failure can come from a root that did not issue
        // the chain (for example its own profile rule): replace this choice before a second root is added.
        val failures = mutableListOf<SigningCheckException>()
        roots.firstNotNullOfOrNull { root ->
            try {
                validate(leaf, intermediates, root, host, window, provider)
            } catch (exception: SigningCheckException) {
                failures += exception
                null
            }
        } ?: signingFailure(failures.firstOrNull { it.rule != CHAIN_ROOT }?.rule ?: CHAIN_ROOT)
    } catch (exception: SigningCheckException) {
        ChainResult.Rejected(reason(exception.rule), exception.rule)
    }

    private class Window(val now: Long, val created: Long, val expires: Long)

    private enum class Role { LEAF, INTERMEDIATE, ROOT }

    private class Extension(val oid: String, val critical: Boolean, val value: ByteArray)

    /** The fields of one certificate after the encoding rules; the profile rules come later. */
    private class Certificate(
        val tbs: ByteArray,
        val signature: ByteArray,
        val serial: ByteArray,
        val issuer: ByteArray,
        val subject: ByteArray,
        val spki: ByteArray,
        val notBefore: Long,
        val notAfter: Long,
        val extensions: List<Extension>
    ) {
        var subjectKeyId: ByteArray? = null
        var authorityKeyId: ByteArray? = null
        var permitted: List<String>? = null
        var names: List<String> = emptyList()
    }

    @Suppress("LongParameterList") // The chain, its trust and the clock of one verification.
    private fun validate(
        leafBytes: ByteArray,
        chainBytes: List<ByteArray>,
        rootBytes: ByteArray,
        host: String,
        window: Window,
        provider: Provider
    ): ChainResult.Verified {
        val leaf = certificate(leafBytes)
        val intermediates = chainBytes.map { certificate(it) }
        val root = certificate(rootBytes)
        profile(leaf, Role.LEAF)
        intermediates.forEachIndexed { index, intermediate -> profile(intermediate, Role.INTERMEDIATE, index) }
        profile(root, Role.ROOT, intermediates.size)
        val path = listOf(leaf) + intermediates + root
        // libdd-rc finds the leaf by its SKI, so no other certificate can have it.
        signingCheck(path.drop(1).none { it.subjectKeyId.contentEquals(leaf.subjectKeyId) }, KEY_IDENTIFIER)
        path.zipWithNext().forEach { (child, parent) -> link(child, parent, parent === root, provider) }
        intermediates.forEach { intermediate ->
            intermediate.permitted?.let { permitted ->
                signingCheck(
                    leaf.names.all { name -> permitted.any { within(name, it) } },
                    NAME_CONSTRAINTS_PERMITTED
                )
            }
        }
        signingCheck(host in leaf.names, LEAF_SITE_HOST)
        signingCheck(leaf.notAfter - leaf.notBefore <= MAX_LEAF_LIFETIME_SECONDS, LEAF_LIFETIME)
        path.forEach {
            signingCheck(
                it.notBefore <= window.now && window.now < it.notAfter &&
                    it.notBefore <= window.created && window.expires <= it.notAfter,
                CERTIFICATE_TIME
            )
        }
        // RFC 5280 section 4.1.2.2: a positive serial of 1 to 20 octets.
        path.forEach { certificate ->
            val serial = certificate.serial
            signingCheck(
                serial.size <= MAX_SERIAL_BYTES && serial[0] >= 0 && serial.any { it != 0.toByte() },
                CERTIFICATE_SERIAL
            )
        }
        val leafKey = signingPublicKey(leaf.spki, provider) ?: signingFailure(CERTIFICATE_ENCODING)
        return ChainResult.Verified(leafKey, signingAnchor(root.spki))
    }

    private fun link(child: Certificate, parent: Certificate, toRoot: Boolean, provider: Provider) {
        val rule = if (toRoot) CHAIN_ROOT else CHAIN_LINK
        val key = signingPublicKey(parent.spki, provider)
        signingCheck(
            strictSignature(child.signature) && key != null &&
                verifySignature(provider, key, child.tbs, child.signature),
            rule
        )
        signingCheck(child.issuer.contentEquals(parent.subject), if (toRoot) rule else CHAIN_NAME)
        signingCheck(child.authorityKeyId.contentEquals(parent.subjectKeyId), KEY_IDENTIFIER)
        signingCheck(
            parent.notBefore <= child.notBefore && child.notAfter <= parent.notAfter,
            VALIDITY_CONTAINMENT
        )
    }

    /** The encoding rules (`certificate-size`, `certificate-encoding`): one ECDSA P-256 SHA-256 X.509 v3 certificate. */
    // One check for each field of the restricted profile; the indexes are the X.509 field positions.
    @Suppress("CyclomaticComplexMethod", "MagicNumber")
    private fun certificate(bytes: ByteArray): Certificate {
        signingCheck(bytes.size in 1..MAX_CERTIFICATE_BYTES, CERTIFICATE_SIZE)
        val cert = SigningDer.read(bytes).sequence()
        encoding(cert.size == 3)
        val tbs = cert[0].sequence()
        encoding(tbs.size == 8 && tbs[0].encoded.contentEquals(VERSION_3) && tbs[1].tag == INTEGER_TAG)
        encoding(cert[1].encoded.contentEquals(ECDSA_SHA256) && tbs[2].encoded.contentEquals(ECDSA_SHA256))
        encoding(cert[2].tag == BIT_STRING_TAG && cert[2].value[0] == 0.toByte())
        validateName(tbs[3])
        validateName(tbs[5])
        val validity = tbs[4].sequence()
        encoding(validity.size == 2)
        val notBefore = signingTime(validity[0])
        val notAfter = signingTime(validity[1])
        encoding(notBefore < notAfter && notAfter <= MAX_SAFE_INTEGER)
        val spki = tbs[6].sequence()
        encoding(spki.size == 2 && spki[0].encoded.contentEquals(P256_SPKI_ALGORITHM))
        encoding(
            spki[1].tag == BIT_STRING_TAG && spki[1].value.size == P256_POINT_BIT_STRING_BYTES &&
                spki[1].value[0] == 0.toByte() && spki[1].value[1] == UNCOMPRESSED_POINT
        )
        encoding(tbs[7].tag == EXTENSIONS_TAG && tbs[7].children.size == 1)
        val extensions = tbs[7].children[0].sequence().map { extension ->
            val fields = extension.sequence()
            encoding(fields.size in 2..3 && fields[0].tag == OID_TAG && fields[fields.size - 1].tag == OCTET_STRING_TAG)
            val critical = fields.size == 3
            if (critical) encoding(fields[1].encoded.contentEquals(TRUE))
            Extension(fields[0].value.signingBytes().hex(), critical, fields[fields.size - 1].value)
        }
        return Certificate(
            tbs = cert[0].encoded,
            signature = signingSlice(cert[2].value, 1, cert[2].value.size),
            serial = tbs[1].value,
            issuer = tbs[3].encoded,
            subject = tbs[5].encoded,
            spki = tbs[6].encoded,
            notBefore = notBefore,
            notAfter = notAfter,
            extensions = extensions
        )
    }

    private fun validateName(name: SigningDer) {
        name.sequence().forEach { rdn ->
            encoding(rdn.tag == SET_TAG && rdn.children.isNotEmpty())
            rdn.children.forEach { attribute ->
                val pair = attribute.sequence()
                encoding(pair.size == 2 && pair[0].tag == OID_TAG)
            }
        }
    }

    /** The extension and role rules of [certificate]. [index] is the intermediate index, or the root path size. */
    @Suppress("CyclomaticComplexMethod", "LongMethod") // The profile of each role, in the corpus check order.
    private fun profile(certificate: Certificate, role: Role, index: Int = 0) {
        val values = linkedMapOf<String, Extension>()
        certificate.extensions.forEach { extension ->
            encoding(extension.oid !in values)
            SigningDer.read(extension.value)
            signingCheck(extension.oid !in FORBIDDEN_EXTENSIONS, UNSUPPORTED_CONSTRAINT)
            signingCheck(extension.oid in KNOWN_EXTENSIONS || !extension.critical, CRITICAL_EXTENSION)
            values[extension.oid] = extension
        }
        values[SUBJECT_KEY_ID]?.let {
            val node = SigningDer.read(it.value)
            signingCheck(node.tag == OCTET_STRING_TAG && node.value.size in KEY_ID_BYTES, KEY_IDENTIFIER)
            certificate.subjectKeyId = node.value
        }
        values[AUTHORITY_KEY_ID]?.let {
            val node = SigningDer.read(it.value)
            signingCheck(
                node.tag == SEQUENCE_TAG && node.children.size == 1 && node.children[0].tag == KEY_ID_TAG &&
                    node.children[0].value.size in KEY_ID_BYTES,
                KEY_IDENTIFIER
            )
            certificate.authorityKeyId = node.children[0].value
        }
        values[NAME_CONSTRAINTS_OID]?.let {
            signingCheck(role == Role.INTERMEDIATE, NAME_CONSTRAINTS)
            certificate.permitted = permittedNames(it)
        }
        if (role == Role.LEAF) {
            certificate.names = dnsNames(values[SUBJECT_ALT_NAME] ?: signingFailure(LEAF_SAN))
        }
        signingCheck(role != Role.INTERMEDIATE || SUBJECT_ALT_NAME !in values, INTERMEDIATE_SAN)
        val purposes = values[EXTENDED_KEY_USAGE]?.let { extendedKeyUsages(it, ekuRule(role)) }
        when (role) {
            Role.LEAF -> {
                values[BASIC_CONSTRAINTS]?.let {
                    val (isCa, pathLength) = basicConstraints(it, LEAF_BASIC_CONSTRAINTS)
                    signingCheck(!isCa && pathLength == null, LEAF_BASIC_CONSTRAINTS)
                }
                signingCheck(usage(values[KEY_USAGE], LEAF_KEY_USAGE_BITS), LEAF_KEY_USAGE)
                signingCheck(purposes != null && CODE_SIGNING_EKU in purposes, LEAF_EKU)
            }
            Role.INTERMEDIATE -> {
                val basic = values[BASIC_CONSTRAINTS] ?: signingFailure(INTERMEDIATE_BASIC_CONSTRAINTS)
                val (isCa, pathLength) = basicConstraints(basic, INTERMEDIATE_BASIC_CONSTRAINTS)
                signingCheck(basic.critical && isCa, INTERMEDIATE_BASIC_CONSTRAINTS)
                signingCheck(pathLength != null && pathLength in index..MAX_PATH_LENGTH, INTERMEDIATE_PATH_LENGTH)
                signingCheck(usage(values[KEY_USAGE], CA_KEY_USAGE_BITS), INTERMEDIATE_KEY_USAGE)
                signingCheck(purposes == null || CODE_SIGNING_EKU in purposes, INTERMEDIATE_EKU)
            }
            Role.ROOT -> {
                values[BASIC_CONSTRAINTS]?.let {
                    val pathLength = basicConstraints(it, ROOT_PATH_LENGTH).second
                    signingCheck(pathLength == null || pathLength in index..MAX_PATH_LENGTH, ROOT_PATH_LENGTH)
                }
                signingCheck(purposes == null || purposes.any { it in ROOT_EXTENDED_KEY_USAGES }, ROOT_EKU)
            }
        }
        // The pinned root needs an SKI; its AKI is optional (RFC 5280 section 4.2.1.1).
        signingCheck(
            certificate.subjectKeyId != null && (role == Role.ROOT || certificate.authorityKeyId != null),
            KEY_IDENTIFIER
        )
    }

    private fun ekuRule(role: Role): String = when (role) {
        Role.LEAF -> LEAF_EKU
        Role.INTERMEDIATE -> INTERMEDIATE_EKU
        Role.ROOT -> ROOT_EKU
    }

    private fun usage(extension: Extension?, bits: ByteArray): Boolean =
        extension != null && extension.critical && extension.value.contentEquals(bits)

    /** cA (DER omits the default FALSE) and the path length, or null without it. */
    private fun basicConstraints(extension: Extension, rule: String): Pair<Boolean, Long?> {
        val node = SigningDer.read(extension.value)
        signingCheck(node.tag == SEQUENCE_TAG && node.children.size <= 2, rule)
        val fields = node.children.toMutableList()
        val isCa = fields.firstOrNull()?.tag == BOOLEAN_TAG
        if (isCa) {
            signingCheck(fields.removeAt(0).encoded.contentEquals(TRUE), rule)
        }
        val pathLength = fields.firstOrNull()?.let { length ->
            signingCheck(fields.size == 1 && length.tag == INTEGER_TAG && length.value[0] >= 0, rule)
            pathLength(length.value)
        }
        return isCa to pathLength
    }

    private fun extendedKeyUsages(extension: Extension, rule: String): Set<String> {
        val node = SigningDer.read(extension.value)
        signingCheck(node.tag == SEQUENCE_TAG && node.children.isNotEmpty(), rule)
        return node.children.map {
            signingCheck(it.tag == OID_TAG, rule)
            it.value.signingBytes().hex()
        }.toSet()
    }

    /** The leaf SAN dNSNames, lowercased: at least one, dNSName entries only, each in the RFC 5280 DNS syntax. */
    private fun dnsNames(extension: Extension): List<String> {
        val node = SigningDer.read(extension.value)
        signingCheck(node.tag == SEQUENCE_TAG && node.children.isNotEmpty(), LEAF_SAN)
        return node.children.map { name ->
            signingCheck(name.tag == DNS_NAME_TAG && name.value.isNotEmpty(), LEAF_SAN)
            dnsName(name.value, LEAF_SAN)
        }
    }

    /**
     * The permitted dNSName subtrees of a critical nameConstraints, lowercased: no excluded subtrees, no minimum or
     * maximum, and each name in the RFC 5280 DNS syntax.
     */
    private fun permittedNames(extension: Extension): List<String> {
        signingCheck(extension.critical, NAME_CONSTRAINTS)
        val node = SigningDer.read(extension.value)
        signingCheck(
            node.tag == SEQUENCE_TAG && node.children.size == 1 && node.children[0].tag == PERMITTED_SUBTREES_TAG &&
                node.children[0].children.isNotEmpty(),
            NAME_CONSTRAINTS
        )
        return node.children[0].children.map { subtree ->
            signingCheck(
                subtree.tag == SEQUENCE_TAG && subtree.children.size == 1 && subtree.children[0].tag == DNS_NAME_TAG,
                NAME_CONSTRAINTS
            )
            dnsName(subtree.children[0].value, NAME_CONSTRAINTS)
        }
    }

    companion object {
        /** Longest leaf validity (`notAfter - notBefore`): 72 h plus a 5 min backdate, as the edge and issuance. */
        const val MAX_LEAF_LIFETIME_SECONDS: Long = 259500L
        const val MAX_INTERMEDIATES: Int = 3
        const val MAX_CERTIFICATE_BYTES: Int = 4096

        // region Rule codes (ffe-system-test-data `response-signing/rc-detached/ffe-v1/README.md`), in check order.
        const val CHAIN_COUNT: String = "chain-count"
        const val CERTIFICATE_SIZE: String = "certificate-size"
        const val CERTIFICATE_ENCODING: String = "certificate-encoding"
        const val UNSUPPORTED_CONSTRAINT: String = "unsupported-constraint"
        const val CRITICAL_EXTENSION: String = "critical-extension"
        const val KEY_IDENTIFIER: String = "key-identifier"
        const val NAME_CONSTRAINTS: String = "name-constraints"
        const val LEAF_SAN: String = "leaf-san"
        const val LEAF_EKU: String = "leaf-eku"
        const val LEAF_BASIC_CONSTRAINTS: String = "leaf-basic-constraints"
        const val LEAF_KEY_USAGE: String = "leaf-key-usage"
        const val INTERMEDIATE_SAN: String = "intermediate-san"
        const val INTERMEDIATE_EKU: String = "intermediate-eku"
        const val INTERMEDIATE_BASIC_CONSTRAINTS: String = "intermediate-basic-constraints"
        const val INTERMEDIATE_PATH_LENGTH: String = "intermediate-path-length"
        const val INTERMEDIATE_KEY_USAGE: String = "intermediate-key-usage"
        const val ROOT_EKU: String = "root-eku"
        const val ROOT_PATH_LENGTH: String = "root-path-length"
        const val CHAIN_LINK: String = "chain-link"
        const val CHAIN_ROOT: String = "chain-root"
        const val CHAIN_NAME: String = "chain-name"
        const val VALIDITY_CONTAINMENT: String = "validity-containment"
        const val NAME_CONSTRAINTS_PERMITTED: String = "name-constraints-permitted"
        const val LEAF_SITE_HOST: String = "leaf-site-host"
        const val LEAF_LIFETIME: String = "leaf-lifetime"
        const val CERTIFICATE_TIME: String = "certificate-time"
        const val CERTIFICATE_SERIAL: String = "certificate-serial"

        /** Android only: the endpoint has no entry in [ResponseSigningTrustRoots]. */
        const val UNSUPPORTED_SITE: String = "unsupported-site"

        /** Android only: the endpoint entry has no root that decodes. */
        const val MISSING_ANCHOR: String = "missing-anchor"

        /** Android only: the pinned crypto provider (see [SigningProvider]) is missing. */
        const val CRYPTO_PROVIDER: String = "crypto-provider"
        // endregion

        private const val MAX_SAFE_INTEGER = 9007199254740991L
        private const val MAX_PATH_LENGTH = 255L
        private const val MAX_SERIAL_BYTES = 20
        private val KEY_ID_BYTES = 16..64
        private val DNS_NAME_LENGTH = 1..253

        // RFC 5280 preferred name syntax, lowercased: dot-separated labels of 1 to 63 letters, digits and hyphens,
        // with no hyphen first or last.
        private val DNS_NAME = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*")
        private const val BYTE_MASK = 0xff

        private const val BOOLEAN_TAG = 0x01
        private const val INTEGER_TAG = 0x02
        private const val BIT_STRING_TAG = 0x03
        private const val OCTET_STRING_TAG = 0x04
        private const val OID_TAG = 0x06
        private const val SEQUENCE_TAG = 0x30
        private const val SET_TAG = 0x31
        private const val KEY_ID_TAG = 0x80
        private const val DNS_NAME_TAG = 0x82
        private const val PERMITTED_SUBTREES_TAG = 0xa0
        private const val EXTENSIONS_TAG = 0xa3

        private val VERSION_3 = signingHex("a003020102")
        private val TRUE = signingHex("0101ff")
        private val ECDSA_SHA256 = signingHex("300a06082a8648ce3d040302")
        private val P256_SPKI_ALGORITHM = signingHex("301306072a8648ce3d020106082a8648ce3d030107")

        // The BIT STRING of an uncompressed point: no unused bits, 0x04, then x and y.
        private const val P256_POINT_BIT_STRING_BYTES = 66
        private const val UNCOMPRESSED_POINT: Byte = 4
        private val LEAF_KEY_USAGE_BITS = signingHex("03020780")
        private val CA_KEY_USAGE_BITS = signingHex("03020106")

        // Extension OID contents (without tag and length).
        private const val BASIC_CONSTRAINTS = "551d13"
        private const val KEY_USAGE = "551d0f"
        private const val EXTENDED_KEY_USAGE = "551d25"
        private const val SUBJECT_KEY_ID = "551d0e"
        private const val AUTHORITY_KEY_ID = "551d23"
        private const val SUBJECT_ALT_NAME = "551d11"
        private const val NAME_CONSTRAINTS_OID = "551d1e"

        // Policy mappings, policy constraints and inhibitAnyPolicy.
        private val FORBIDDEN_EXTENSIONS = setOf("551d21", "551d24", "551d36")
        private val KNOWN_EXTENSIONS = setOf(
            BASIC_CONSTRAINTS,
            KEY_USAGE,
            EXTENDED_KEY_USAGE,
            SUBJECT_KEY_ID,
            AUTHORITY_KEY_ID,
            SUBJECT_ALT_NAME,
            NAME_CONSTRAINTS_OID
        )

        // PLACEHOLDER: Datadog must assign the production FFE assignment-signing EKU OID (1.3.6.1.4.1.99999.1.1).
        private const val FFE_ASSIGNMENT_SIGNING_EKU = "2b06010401868d1f0101"

        // anyExtendedKeyUsage 2.5.29.37.0.
        private const val ANY_EXTENDED_KEY_USAGE = "551d2500"

        // id-kp-codeSigning 1.3.6.1.5.5.7.3.3.
        private const val CODE_SIGNING_EKU = "2b06010505070303"

        // webpki does not read a trust anchor EKU, so the root keeps its own rule.
        private val ROOT_EXTENDED_KEY_USAGES =
            setOf(FFE_ASSIGNMENT_SIGNING_EKU, CODE_SIGNING_EKU, ANY_EXTENDED_KEY_USAGE)

        internal fun reason(rule: String): SigningFailureReason = when (rule) {
            CERTIFICATE_TIME -> SigningFailureReason.EXPIRED_PROOF
            CHAIN_COUNT, CERTIFICATE_SIZE -> SigningFailureReason.INVALID_PROOF
            CRYPTO_PROVIDER -> SigningFailureReason.UNAVAILABLE_CRYPTO
            MISSING_ANCHOR -> SigningFailureReason.MISSING_ANCHOR
            UNSUPPORTED_SITE -> SigningFailureReason.UNSUPPORTED_SITE
            else -> SigningFailureReason.INVALID_CERTIFICATE
        }

        private fun encoding(condition: Boolean) = signingCheck(condition, CERTIFICATE_ENCODING)

        /** A non-negative minimal DER INTEGER, saturated above [MAX_PATH_LENGTH]; it never overflows. */
        private fun pathLength(value: ByteArray): Long {
            var start = 0
            while (start < value.size && value[start] == 0.toByte()) start++
            return when (value.size - start) {
                0 -> 0L
                1 -> (value[start].toInt() and BYTE_MASK).toLong()
                else -> Long.MAX_VALUE
            }
        }

        /** [name] equals [subtree] or ends with "." + [subtree]. */
        private fun within(name: String, subtree: String): Boolean = name == subtree || name.endsWith(".$subtree")

        // An IA5String in the RFC 5280 DNS syntax, lowercased for the ASCII case-insensitive match.
        private fun dnsName(value: ByteArray, rule: String): String {
            val name = value.toString(Charsets.US_ASCII).lowercase(Locale.US)
            signingCheck(value.size in DNS_NAME_LENGTH && name.matches(DNS_NAME), rule)
            return name
        }

        /** A DER `ECDSA-Sig-Value` with 1 <= r, s < n. The check does not depend on the provider. */
        private fun strictSignature(bytes: ByteArray): Boolean = try {
            val values = SigningDer.read(bytes).sequence()
            values.size == 2 && values.all { integer ->
                val value = integer.value
                val start = if (value.isNotEmpty() && value[0] == 0.toByte()) 1 else 0
                integer.tag == INTEGER_TAG && value.isNotEmpty() && value[0] >= 0 &&
                    value.size - start in 1..P256_N.size && value.any { it != 0.toByte() } &&
                    belowOrder(signingSlice(value, start, value.size))
            }
        } catch (_: SigningCheckException) {
            false
        }

        /** True if the minimal unsigned big-endian [value] is below the order n of the P-256 group. */
        private fun belowOrder(value: ByteArray): Boolean =
            value.size < P256_N.size || (value.size == P256_N.size && signingCompare(value, P256_N) < 0)
    }
}
