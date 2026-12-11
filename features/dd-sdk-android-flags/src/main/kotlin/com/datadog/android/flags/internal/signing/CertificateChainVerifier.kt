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
 * The X.509 chain rules of FFE response signing (the feature-flags-v1 profile with the RC certificate profile). The
 * checks run in the order of the corpus reference verifier, so that the first failed rule is the corpus rule code.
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
     * Verifies [leaf] and 1 to [MAX_INTERMEDIATES] [intermediates] (DER, in any order: the path follows each AKI to
     * the certificate with that SKI) under the pinned roots of the flags [endpoint]. [now] is the device clock, and
     * [created] and [expires] are the proof window of the signature, all in unix seconds. Each certificate validity
     * must contain both.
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
        // One path against all pinned roots, as libdd-rc: it ends at the first root whose SKI is the next AKI, so a
        // failure always comes from the root that issued the chain.
        validate(leaf, intermediates, roots, host, window, provider)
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
        rootBytes: List<ByteArray>,
        host: String,
        window: Window,
        provider: Provider
    ): ChainResult.Verified {
        val leaf = certificate(leafBytes)
        profile(leaf, Role.LEAF)
        val (intermediates, root) = buildPath(leaf, chainBytes, anchors(rootBytes))
        profile(root, Role.ROOT, intermediates.size)
        val path = listOf(leaf) + intermediates + root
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

    /**
     * The intermediates of the path from [leaf] to one of the [anchors], and that root, built as libdd-rc builds it.
     *
     * libdd-rc caches each sent certificate by its SKI; a later one replaces an earlier one with the same SKI. From
     * the leaf, it follows each AKI to the cached certificate with that SKI, until an AKI is the SKI of the pinned
     * root. So the sent order does not matter, a copy of the root in the chain is not used, and a certificate that is
     * not on the path is not checked. A sent certificate that does not decode fails only when the path needs it.
     */
    private fun buildPath(
        leaf: Certificate,
        chainBytes: List<ByteArray>,
        anchors: List<Pair<Certificate, ByteArray?>>
    ): Pair<List<Certificate>, Certificate> {
        val cache = mutableMapOf<String, Certificate>()
        var undecoded: SigningCheckException? = null
        chainBytes.forEach { bytes ->
            try {
                val certificate = certificate(bytes)
                cacheKeyId(certificate)?.let { cache[it.signingBytes().hex()] = certificate }
            } catch (exception: SigningCheckException) {
                if (undecoded == null) undecoded = exception
            }
        }
        val leafKeyId = leaf.subjectKeyId ?: signingFailure(KEY_IDENTIFIER)
        // libdd-rc selects the leaf by its SKI, so no cached certificate can have it.
        signingCheck(leafKeyId.signingBytes().hex() !in cache, KEY_IDENTIFIER)
        val intermediates = mutableListOf<Certificate>()
        var current = leaf
        // profile() requires an AKI on the leaf and on each intermediate.
        var root = anchorFor(current, anchors)
        while (root == null) {
            signingCheck(intermediates.size < MAX_INTERMEDIATES, CHAIN_COUNT)
            val authorityKeyId = current.authorityKeyId ?: signingFailure(KEY_IDENTIFIER)
            val issuer = cache[authorityKeyId.signingBytes().hex()]
            undecoded?.let { if (issuer == null) signingFailure(it.rule) }
            current = issuer ?: signingFailure(KEY_IDENTIFIER)
            profile(current, Role.INTERMEDIATE, intermediates.size)
            intermediates += current
            root = anchorFor(current, anchors)
        }
        return intermediates to root
    }

    /**
     * Each pinned root that decodes, with its SKI. A root that does not decode is skipped; when none decodes, the
     * first one's failure is the result, as in the reference verifier.
     */
    private fun anchors(rootBytes: List<ByteArray>): List<Pair<Certificate, ByteArray?>> {
        var failure: SigningCheckException? = null
        val anchors = rootBytes.mapNotNull { bytes ->
            try {
                certificate(bytes).let { it to subjectKeyIdOrNull(it) }
            } catch (exception: SigningCheckException) {
                if (failure == null) failure = exception
                null
            }
        }
        failure?.let { if (anchors.isEmpty()) signingFailure(it.rule) }
        return anchors
    }

    /** The first of the [anchors] whose SKI is the AKI of [certificate], or null. */
    private fun anchorFor(certificate: Certificate, anchors: List<Pair<Certificate, ByteArray?>>): Certificate? =
        anchors.firstOrNull { (_, keyId) -> keyId != null && certificate.authorityKeyId.contentEquals(keyId) }?.first

    /** The SKI of [certificate] as libdd-rc reads it, or null when it has none or it does not parse. */
    private fun subjectKeyIdOrNull(certificate: Certificate): ByteArray? =
        certificate.extensions.lastOrNull { it.oid == SUBJECT_KEY_ID }?.let { extension ->
            try {
                val node = SigningDer.read(extension.value)
                if (node.tag == DerTag.OCTET_STRING) node.value else null
            } catch (_: SigningCheckException) {
                null
            }
        }

    /**
     * The SKI under which libdd-rc caches a sent certificate, or null. libdd-rc caches a certificate only when it has
     * an SKI and an AKI keyIdentifier of 16 to 64 bytes; it ignores the others.
     */
    private fun cacheKeyId(certificate: Certificate): ByteArray? {
        val authority = certificate.extensions.lastOrNull { it.oid == AUTHORITY_KEY_ID }
            ?.let { authorityKeyId(it.value) }
        val subject = subjectKeyIdOrNull(certificate)
        val cached = authority != null && authority.size in KEY_ID_BYTES &&
            subject != null && subject.size in KEY_ID_BYTES
        return if (cached) subject else null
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
        encoding(tbs.size == 8 && tbs[0].encoded.contentEquals(VERSION_3) && tbs[1].tag == DerTag.INTEGER)
        encoding(cert[1].encoded.contentEquals(ECDSA_SHA256) && tbs[2].encoded.contentEquals(ECDSA_SHA256))
        encoding(cert[2].tag == DerTag.BIT_STRING && cert[2].value[0] == 0.toByte())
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
            spki[1].tag == DerTag.BIT_STRING && spki[1].value.size == P256_POINT_BIT_STRING_BYTES &&
                spki[1].value[0] == 0.toByte() && spki[1].value[1] == UNCOMPRESSED_POINT
        )
        encoding(tbs[7].tag == EXTENSIONS_TAG && tbs[7].children.size == 1)
        val extensions = tbs[7].children[0].sequence().map { extension ->
            val fields = extension.sequence()
            encoding(
                fields.size in 2..3 && fields[0].tag == DerTag.OID &&
                    fields[fields.size - 1].tag == DerTag.OCTET_STRING
            )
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
            encoding(rdn.tag == DerTag.SET && rdn.children.isNotEmpty())
            rdn.children.forEach { attribute ->
                val pair = attribute.sequence()
                encoding(pair.size == 2 && pair[0].tag == DerTag.OID)
            }
        }
    }

    /** The extension and role rules of [certificate]. [index] is the intermediate index, or the root path size. */
    @Suppress("CyclomaticComplexMethod", "LongMethod") // The profile of each role, in the corpus check order.
    private fun profile(certificate: Certificate, role: Role, index: Int = 0) {
        val values = linkedMapOf<String, Extension>()
        certificate.extensions.forEach { extension ->
            encoding(extension.oid !in values)
            // libdd-rc reads only the start of the AKI (see authorityKeyId), so its other bytes have no DER rule.
            if (extension.oid != AUTHORITY_KEY_ID) SigningDer.read(extension.value)
            signingCheck(extension.oid !in FORBIDDEN_EXTENSIONS, UNSUPPORTED_CONSTRAINT)
            signingCheck(extension.oid in KNOWN_EXTENSIONS || !extension.critical, CRITICAL_EXTENSION)
            values[extension.oid] = extension
        }
        values[SUBJECT_KEY_ID]?.let {
            val node = SigningDer.read(it.value)
            signingCheck(node.tag == DerTag.OCTET_STRING && node.value.size in KEY_ID_BYTES, KEY_IDENTIFIER)
            certificate.subjectKeyId = node.value
        }
        values[AUTHORITY_KEY_ID]?.let {
            val keyId = authorityKeyId(it.value)
            signingCheck(keyId != null && keyId.size in KEY_ID_BYTES, KEY_IDENTIFIER)
            certificate.authorityKeyId = keyId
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
                signingCheck(purposes == null || CODE_SIGNING_EKU in purposes, LEAF_EKU)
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
        signingCheck(node.tag == DerTag.SEQUENCE && node.children.size <= 2, rule)
        val fields = node.children.toMutableList()
        val isCa = fields.firstOrNull()?.tag == DerTag.BOOLEAN
        if (isCa) {
            signingCheck(fields.removeAt(0).encoded.contentEquals(TRUE), rule)
        }
        val pathLength = fields.firstOrNull()?.let { length ->
            signingCheck(fields.size == 1 && length.tag == DerTag.INTEGER && length.value[0] >= 0, rule)
            pathLength(length.value)
        }
        return isCa to pathLength
    }

    private fun extendedKeyUsages(extension: Extension, rule: String): Set<String> {
        val node = SigningDer.read(extension.value)
        signingCheck(node.tag == DerTag.SEQUENCE && node.children.isNotEmpty(), rule)
        return node.children.map {
            signingCheck(it.tag == DerTag.OID, rule)
            it.value.signingBytes().hex()
        }.toSet()
    }

    /** The leaf SAN dNSNames, lowercased: at least one, dNSName entries only, each in the RFC 5280 DNS syntax. */
    private fun dnsNames(extension: Extension): List<String> {
        val node = SigningDer.read(extension.value)
        signingCheck(node.tag == DerTag.SEQUENCE && node.children.isNotEmpty(), LEAF_SAN)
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
            node.tag == DerTag.SEQUENCE && node.children.size == 1 && node.children[0].tag == PERMITTED_SUBTREES_TAG &&
                node.children[0].children.isNotEmpty(),
            NAME_CONSTRAINTS
        )
        return node.children[0].children.map { subtree ->
            signingCheck(
                subtree.tag == DerTag.SEQUENCE && subtree.children.size == 1 && subtree.children[0].tag == DNS_NAME_TAG,
                NAME_CONSTRAINTS
            )
            dnsName(subtree.children[0].value, NAME_CONSTRAINTS)
        }
    }

    companion object {
        /**
         * Longest leaf validity (`notAfter - notBefore`): 120 days plus a 5 min backdate. It was 72 h; it is 120 days
         * until the leaf rotator ships.
         */
        const val MAX_LEAF_LIFETIME_SECONDS: Long = 120L * 86_400L + 300L

        /** The most intermediates in the chain header and in a built path (libdd-rc `MAX_INTERMEDIATES`). */
        const val MAX_INTERMEDIATES: Int = 6
        const val MAX_CERTIFICATE_BYTES: Int = 4096

        // region Rule codes (ffe-system-test-data `response-signing/rc-detached/feature-flags-v1/README.md`).
        // The checks run in the PROFILE.md "Check order"; this list is not in that order.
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
        // Compiled on the first name check, not when the class loads.
        private val DNS_NAME by lazy {
            Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*")
        }
        private const val BYTE_MASK = 0xff
        private const val LENIENT_LENGTH_OCTETS = 3

        // Context-specific tags of the profile (X.690 §8.1.2.2, class bits 0x80), as RFC 5280 defines them.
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

        // anyExtendedKeyUsage 2.5.29.37.0.
        private const val ANY_EXTENDED_KEY_USAGE = "551d2500"

        // id-kp-codeSigning 1.3.6.1.5.5.7.3.3.
        private const val CODE_SIGNING_EKU = "2b06010505070303"

        // webpki does not read a trust anchor EKU, so the root keeps its own rule.
        private val ROOT_EXTENDED_KEY_USAGES =
            setOf(CODE_SIGNING_EKU, ANY_EXTENDED_KEY_USAGE)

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

        /**
         * The keyIdentifier of an AKI [value], as libdd-rc reads it (x509-parser): a SEQUENCE that starts with [0].
         * libdd-rc ignores the fields and bytes after [0] (authorityCertIssuer, authorityCertSerialNumber, other data),
         * so this does not read them. Null when the value is not a SEQUENCE or [0] is not its first item.
         */
        private fun authorityKeyId(value: ByteArray): ByteArray? {
            val isSequence = value.isNotEmpty() && value[0].toInt() and BYTE_MASK == DerTag.SEQUENCE
            val sequence = if (isSequence) lenientContent(value, 0, value.size) else null
            val startsWithKeyId = sequence != null && sequence.first < value.size &&
                value[sequence.first].toInt() and BYTE_MASK == KEY_ID_TAG
            // startsWithKeyId implies sequence != null, so the compiler smart-casts it here.
            val identifier = if (startsWithKeyId) lenientContent(value, sequence.first, sequence.last + 1) else null
            return identifier?.let { signingSlice(value, it.first, it.last + 1) }
        }

        /**
         * The content range of the TLV at [offset] inside [limit], as x509-parser reads a header: a length of up to 3
         * octets with no zero first octet, or null. It does not apply the other DER rules of [SigningDer].
         */
        private fun lenientContent(bytes: ByteArray, offset: Int, limit: Int): IntRange? {
            if (offset + 2 > limit) return null
            var length = bytes[offset + 1].toInt() and BYTE_MASK
            var start = offset + 2
            var valid = true
            if (length and DerTag.LONG_FORM_BIT != 0) {
                val count = length and DerTag.LENGTH_COUNT_MASK
                valid = count in 1..LENIENT_LENGTH_OCTETS && start + count <= limit && bytes[start] != 0.toByte()
                if (valid) {
                    length = 0
                    repeat(count) { length = (length shl Byte.SIZE_BITS) or (bytes[start++].toInt() and BYTE_MASK) }
                    valid = length >= DerTag.LONG_FORM_BIT
                }
            }
            return if (valid && start + length <= limit) start until start + length else null
        }

        /** A DER `ECDSA-Sig-Value` with 1 <= r, s < n. The check does not depend on the provider. */
        private fun strictSignature(bytes: ByteArray): Boolean = try {
            val values = SigningDer.read(bytes).sequence()
            values.size == 2 && values.all { integer ->
                val value = integer.value
                val start = if (value.isNotEmpty() && value[0] == 0.toByte()) 1 else 0
                integer.tag == DerTag.INTEGER && value.isNotEmpty() && value[0] >= 0 &&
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
