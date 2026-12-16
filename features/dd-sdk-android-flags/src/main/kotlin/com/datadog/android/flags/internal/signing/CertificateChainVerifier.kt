/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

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
     * chain, in the form of the `x-dd-feature-flags-signing` request header (see [SigningBytes.anchor]).
     */
    class Verified(val leafPublicKey: PublicKey, val anchorId: String) : ChainResult()

    /** [rule] is the first rule that failed; [reason] is its failure reason. */
    class Rejected(val rule: SigningRule) : ChainResult() {
        val reason: SigningFailureReason get() = rule.reason
    }
}

/**
 * The X.509 chain rules of FFE response signing (the feature-flags-v1 profile with the RC certificate profile). The
 * checks run in the order of the corpus reference verifier, so that the first failed rule is the corpus rule code.
 * [SigningCertificateParser] applies the encoding rules; this class applies the profile rules.
 *
 * The pinned roots never enter a system trust store or path builder. The verifier keeps no state between calls.
 *
 * @param provider the JCA provider for every key and signature. The caller resolves it once, by name (see
 * [SigningProvider]); the verifier never uses `Security` provider order.
 */
internal class CertificateChainVerifier(
    private val provider: Provider
) {

    /**
     * Verifies [leaf] under the pinned roots of the flags [endpoint]. The chain header carries 1 to
     * [MAX_INTERMEDIATES] [intermediates] (DER, in any order: the path follows each AKI to the certificate with that
     * SKI). The built path has 0 to [MAX_INTERMEDIATES] intermediates: it has 0 when a pinned root issued the leaf.
     * A sent certificate that is not on the path is not checked. [now] is the device clock, and [created] and
     * [expires] are the proof window of the signature, all in unix seconds. Each certificate validity must contain
     * both.
     *
     * A profile rule failure is a [ChainResult.Rejected]. An unexpected exception from the [provider] propagates: the
     * verifier is an internal library, and the flags download that calls it catches every exception and reports the
     * failure through the OpenFeature provider's error codes.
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
            ?: return ChainResult.Rejected(SigningRule.UNSUPPORTED_SITE)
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
        SigningRule.CHAIN_COUNT.enforce(intermediates.size in 1..MAX_INTERMEDIATES)
        val roots = environment.roots.mapNotNull { it.parse }
        SigningRule.MISSING_ANCHOR.enforce(roots.isNotEmpty())
        val window = Window(now, created, expires)
        val host = environment.leafHost.lowercase(Locale.US)
        // One path against all pinned roots, as libdd-rc: it ends at the first root whose SKI is the next AKI, so a
        // failure always comes from the root that issued the chain.
        validate(leaf, intermediates, roots, host, window)
    } catch (exception: SigningCheckException) {
        ChainResult.Rejected(exception.rule)
    }

    private class Window(val now: Long, val created: Long, val expires: Long)

    private enum class Role { LEAF, INTERMEDIATE, ROOT }

    /**
     * A certificate that passed the profile rules of its role. [subjectKeyId] is the checked SKI. [authorityKeyId] is
     * the checked AKI; only a root may have none. [names] are the leaf SAN dNSNames, and [permitted] the
     * nameConstraints of an intermediate.
     */
    private class ProfiledCertificate(
        val certificate: ParsedCertificate,
        val subjectKeyId: ByteArray,
        val authorityKeyId: ByteArray?,
        val names: List<String>,
        val permitted: List<String>?
    )

    /** The intermediates from the leaf to [root], in path order. */
    private class CertificatePath(val intermediates: List<ProfiledCertificate>, val root: ParsedCertificate)

    private fun validate(
        leafBytes: ByteArray,
        chainBytes: List<ByteArray>,
        roots: List<CertificateParse>,
        host: String,
        window: Window
    ): ChainResult.Verified {
        val leaf = profile(SigningCertificateParser.parse(leafBytes), Role.LEAF, 0)
        val built = buildPath(leaf, chainBytes, anchors(roots))
        val intermediates = built.intermediates
        val root = profile(built.root, Role.ROOT, intermediates.size)
        val path = listOf(leaf) + intermediates + root
        path.zipWithNext().forEach { (child, parent) -> link(child, parent, parent === root) }
        intermediates.forEach { intermediate ->
            intermediate.permitted?.let { permitted ->
                SigningRule.NAME_CONSTRAINTS_PERMITTED.enforce(
                    leaf.names.all { name -> permitted.any { within(name, it) } }
                )
            }
        }
        SigningRule.LEAF_SITE_HOST.enforce(host in leaf.names)
        val leafCertificate = leaf.certificate
        SigningRule.LEAF_LIFETIME.enforce(
            leafCertificate.notAfter - leafCertificate.notBefore <= MAX_LEAF_LIFETIME_SECONDS
        )
        path.forEach {
            val certificate = it.certificate
            SigningRule.CERTIFICATE_TIME.enforce(
                certificate.notBefore <= window.now && window.now < certificate.notAfter &&
                    certificate.notBefore <= window.created && window.expires <= certificate.notAfter
            )
        }
        // RFC 5280 section 4.1.2.2: a positive serial of 1 to 20 octets.
        path.forEach {
            val serial = it.certificate.serial
            SigningRule.CERTIFICATE_SERIAL.enforce(
                serial.size <= MAX_SERIAL_BYTES && serial[0] >= 0 && serial.any { byte -> byte != 0.toByte() }
            )
        }
        val leafKey = SigningCrypto.publicKey(leafCertificate.spki, provider)
            ?: SigningRule.CERTIFICATE_ENCODING.reject()
        return ChainResult.Verified(leafKey, SigningBytes.anchor(root.certificate.spki))
    }

    /**
     * The path from [leaf] to one of the [anchors], built as libdd-rc builds it.
     *
     * libdd-rc caches each sent certificate by its SKI; a later one replaces an earlier one with the same SKI. From
     * the leaf, it follows each AKI to the cached certificate with that SKI, until an AKI is the SKI of the pinned
     * root. So the sent order does not matter, a copy of the root in the chain is not used, and a certificate that is
     * not on the path is not checked. A sent certificate that does not decode fails only when the path needs it.
     */
    private fun buildPath(
        leaf: ProfiledCertificate,
        chainBytes: List<ByteArray>,
        anchors: List<ParsedCertificate>
    ): CertificatePath {
        val cache = mutableMapOf<String, ParsedCertificate>()
        var undecoded: SigningRule? = null
        chainBytes.forEach { bytes ->
            when (val parse = SigningCertificateParser.tryParse(bytes)) {
                is CertificateParse.Parsed -> cacheKeyId(parse.certificate)?.let {
                    cache[SigningBytes.toHex(it)] = parse.certificate
                }
                is CertificateParse.Failed -> if (undecoded == null) undecoded = parse.rule
            }
        }
        // libdd-rc selects the leaf by its SKI, so no cached certificate can have it.
        SigningRule.KEY_IDENTIFIER.enforce(SigningBytes.toHex(leaf.subjectKeyId) !in cache)
        val intermediates = mutableListOf<ProfiledCertificate>()
        var current = leaf
        var root = anchorFor(current, anchors)
        while (root == null) {
            SigningRule.CHAIN_COUNT.enforce(intermediates.size < MAX_INTERMEDIATES)
            // profile() requires an AKI on the leaf and on each intermediate.
            val authorityKeyId = current.authorityKeyId ?: SigningRule.KEY_IDENTIFIER.reject()
            val issuer = cache[SigningBytes.toHex(authorityKeyId)]
            undecoded?.let { if (issuer == null) it.reject() }
            current = profile(issuer ?: SigningRule.KEY_IDENTIFIER.reject(), Role.INTERMEDIATE, intermediates.size)
            intermediates += current
            root = anchorFor(current, anchors)
        }
        return CertificatePath(intermediates, root)
    }

    /**
     * Each pinned root that decodes. A root that does not decode is skipped; when none decodes, the first one's
     * failure is the result, as in the reference verifier.
     */
    private fun anchors(roots: List<CertificateParse>): List<ParsedCertificate> {
        val anchors = roots.filterIsInstance<CertificateParse.Parsed>().map { it.certificate }
        if (anchors.isEmpty()) roots.filterIsInstance<CertificateParse.Failed>().firstOrNull()?.rule?.reject()
        return anchors
    }

    /** The first of the [anchors] whose SKI is the AKI of [certificate], or null. */
    private fun anchorFor(certificate: ProfiledCertificate, anchors: List<ParsedCertificate>): ParsedCertificate? =
        anchors.firstOrNull { anchor ->
            val keyId = anchor.extensions.subjectKeyId
            keyId != null && certificate.authorityKeyId.contentEquals(keyId)
        }

    /**
     * The SKI under which libdd-rc caches a sent certificate, or null. libdd-rc caches a certificate only when it has
     * an SKI and an AKI keyIdentifier of 16 to 64 bytes; it ignores the others.
     */
    private fun cacheKeyId(certificate: ParsedCertificate): ByteArray? {
        val authority = certificate.extensions.authorityKeyId
        val subject = certificate.extensions.subjectKeyId
        val cached = authority != null && authority.size in KEY_ID_BYTES &&
            subject != null && subject.size in KEY_ID_BYTES
        return if (cached) subject else null
    }

    private fun link(child: ProfiledCertificate, parent: ProfiledCertificate, toRoot: Boolean) {
        val rule = if (toRoot) SigningRule.CHAIN_ROOT else SigningRule.CHAIN_LINK
        val childCertificate = child.certificate
        val parentCertificate = parent.certificate
        val key = SigningCrypto.publicKey(parentCertificate.spki, provider)
        rule.enforce(
            SigningCrypto.isStrictSignature(childCertificate.signature) && key != null &&
                SigningCrypto.verify(provider, key, childCertificate.tbs, childCertificate.signature)
        )
        (if (toRoot) rule else SigningRule.CHAIN_NAME).enforce(
            childCertificate.issuer.contentEquals(parentCertificate.subject)
        )
        SigningRule.KEY_IDENTIFIER.enforce(child.authorityKeyId.contentEquals(parent.subjectKeyId))
        SigningRule.VALIDITY_CONTAINMENT.enforce(
            parentCertificate.notBefore <= childCertificate.notBefore &&
                childCertificate.notAfter <= parentCertificate.notAfter
        )
    }

    /** The extension and role rules of [certificate]. [index] is the intermediate index, or the root path size. */
    @Suppress("CyclomaticComplexMethod", "LongMethod") // The profile of each role, in the corpus check order.
    private fun profile(certificate: ParsedCertificate, role: Role, index: Int): ProfiledCertificate {
        val extensions = certificate.extensions
        val seen = mutableSetOf<String>()
        extensions.all.forEach { extension ->
            SigningRule.CERTIFICATE_ENCODING.enforce(seen.add(extension.oid))
            // libdd-rc reads only the start of the AKI (see SigningCertificateParser), so its other bytes have no
            // DER rule.
            SigningRule.CERTIFICATE_ENCODING.enforce(
                extension.oid == ExtensionOid.AUTHORITY_KEY_ID || extension.node != null
            )
            SigningRule.UNSUPPORTED_CONSTRAINT.enforce(extension.oid !in ExtensionOid.FORBIDDEN)
            SigningRule.CRITICAL_EXTENSION.enforce(extension.oid in ExtensionOid.KNOWN || !extension.critical)
        }
        val subjectKeyId = extensions.subjectKeyId
        if (extensions.has(ExtensionOid.SUBJECT_KEY_ID)) {
            SigningRule.KEY_IDENTIFIER.enforce(subjectKeyId != null && subjectKeyId.size in KEY_ID_BYTES)
        }
        val authorityKeyId = extensions.authorityKeyId
        val hasAuthorityKeyId = extensions.has(ExtensionOid.AUTHORITY_KEY_ID)
        if (hasAuthorityKeyId) {
            SigningRule.KEY_IDENTIFIER.enforce(authorityKeyId != null && authorityKeyId.size in KEY_ID_BYTES)
        }
        val permitted = extensions.nameConstraints?.let {
            SigningRule.NAME_CONSTRAINTS.enforce(role == Role.INTERMEDIATE && it.extension.critical)
            it.value ?: SigningRule.NAME_CONSTRAINTS.reject()
        }
        val names = if (role == Role.LEAF) {
            extensions.subjectAltNames?.value ?: SigningRule.LEAF_SAN.reject()
        } else {
            emptyList()
        }
        SigningRule.INTERMEDIATE_SAN.enforce(role != Role.INTERMEDIATE || extensions.subjectAltNames == null)
        val ekuRule = ekuRule(role)
        val purposes = extensions.extendedKeyUsage?.let { it.value ?: ekuRule.reject() }
        val basic = extensions.basicConstraints
        when (role) {
            Role.LEAF -> {
                basic?.let {
                    val constraints = it.value ?: SigningRule.LEAF_BASIC_CONSTRAINTS.reject()
                    SigningRule.LEAF_BASIC_CONSTRAINTS.enforce(!constraints.isCa && constraints.pathLength == null)
                }
                SigningRule.LEAF_KEY_USAGE.enforce(usage(extensions.keyUsage, LEAF_KEY_USAGE_BITS))
                SigningRule.LEAF_EKU.enforce(purposes == null || CODE_SIGNING_EKU in purposes)
            }
            Role.INTERMEDIATE -> {
                val rule = SigningRule.INTERMEDIATE_BASIC_CONSTRAINTS
                val extension = basic ?: rule.reject()
                val constraints = extension.value ?: rule.reject()
                rule.enforce(extension.extension.critical && constraints.isCa)
                val pathLength = constraints.pathLength
                SigningRule.INTERMEDIATE_PATH_LENGTH.enforce(pathLength != null && pathLength in index..MAX_PATH_LENGTH)
                SigningRule.INTERMEDIATE_KEY_USAGE.enforce(usage(extensions.keyUsage, CA_KEY_USAGE_BITS))
                SigningRule.INTERMEDIATE_EKU.enforce(purposes == null || CODE_SIGNING_EKU in purposes)
            }
            Role.ROOT -> {
                basic?.let {
                    val pathLength = (it.value ?: SigningRule.ROOT_PATH_LENGTH.reject()).pathLength
                    SigningRule.ROOT_PATH_LENGTH.enforce(pathLength == null || pathLength in index..MAX_PATH_LENGTH)
                }
                SigningRule.ROOT_EKU.enforce(purposes == null || purposes.any { it in ROOT_EXTENDED_KEY_USAGES })
            }
        }
        // The pinned root needs an SKI; its AKI is optional (RFC 5280 section 4.2.1.1).
        val checkedSubjectKeyId = subjectKeyId ?: SigningRule.KEY_IDENTIFIER.reject()
        SigningRule.KEY_IDENTIFIER.enforce(role == Role.ROOT || hasAuthorityKeyId)
        return ProfiledCertificate(
            certificate = certificate,
            subjectKeyId = checkedSubjectKeyId,
            authorityKeyId = if (hasAuthorityKeyId) authorityKeyId else null,
            names = names,
            permitted = permitted
        )
    }

    private fun ekuRule(role: Role): SigningRule = when (role) {
        Role.LEAF -> SigningRule.LEAF_EKU
        Role.INTERMEDIATE -> SigningRule.INTERMEDIATE_EKU
        Role.ROOT -> SigningRule.ROOT_EKU
    }

    private fun usage(extension: CertificateExtension?, bits: ByteArray): Boolean =
        extension != null && extension.critical && extension.value.contentEquals(bits)

    companion object {
        /**
         * Longest leaf validity (`notAfter - notBefore`): 120 days plus a 5 min backdate. This is a temporary limit for
         * the first signing leaf, until the leaf rotator issues short-lived leaves. FFL-3963 tracks the move back to
         * short-lived leaves.
         */
        const val MAX_LEAF_LIFETIME_SECONDS: Long = 120L * 86_400L + 300L

        /** The most intermediates in the chain header and in a built path (libdd-rc `MAX_INTERMEDIATES`). */
        const val MAX_INTERMEDIATES: Int = 6

        private const val MAX_PATH_LENGTH = 255L
        private const val MAX_SERIAL_BYTES = 20
        private val KEY_ID_BYTES = 16..64

        private val LEAF_KEY_USAGE_BITS = SigningBytes.fromHex("03020780")
        private val CA_KEY_USAGE_BITS = SigningBytes.fromHex("03020106")

        // anyExtendedKeyUsage 2.5.29.37.0.
        private const val ANY_EXTENDED_KEY_USAGE = "551d2500"

        // id-kp-codeSigning 1.3.6.1.5.5.7.3.3.
        private const val CODE_SIGNING_EKU = "2b06010505070303"

        // webpki does not read a trust anchor EKU, so the root keeps its own rule.
        private val ROOT_EXTENDED_KEY_USAGES = setOf(CODE_SIGNING_EKU, ANY_EXTENDED_KEY_USAGE)

        /** [name] equals [subtree] or ends with "." + [subtree]. */
        private fun within(name: String, subtree: String): Boolean = name == subtree || name.endsWith(".$subtree")
    }
}
