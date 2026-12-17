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
        val roots = environment.roots.mapNotNull { root -> root.parse?.let { root to it } }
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
     * A certificate that passed the profile rules of its role. [subjectKeyId] and [authorityKeyId] are the checked SKI
     * and AKI keyIdentifier. [names] are the leaf SAN dNSNames, and [constraints] the nameConstraints of a CA.
     */
    private class ProfiledCertificate(
        val certificate: ParsedCertificate,
        val subjectKeyId: ByteArray,
        val authorityKeyId: ByteArray,
        val names: List<String>,
        val constraints: NameConstraints?
    )

    /** The intermediates from the leaf to [root], in path order. [anchorId] is the precomputed anchor of [root]. */
    private class CertificatePath(
        val intermediates: List<ProfiledCertificate>,
        val root: ParsedCertificate,
        val anchorId: String
    )

    /** A pinned root that parsed, with its precomputed [anchorId] (see [PinnedRoot.anchor]). */
    private class Anchor(val certificate: ParsedCertificate, val anchorId: String)

    /**
     * The chain rules in the order of the corpus reference verifier (`validate_chain` and `check_serials` of
     * ffe-system-test-data `ci/response_signing_certificates.py`), which models libdd-rc.
     */
    private fun validate(
        leafBytes: ByteArray,
        chainBytes: List<ByteArray>,
        roots: List<Pair<PinnedRoot, CertificateParse>>,
        host: String,
        window: Window
    ): ChainResult.Verified {
        val leaf = profile(SigningCertificateParser.parse(leafBytes), Role.LEAF, 0)
        val built = buildPath(leaf, chainBytes, anchors(roots))
        val intermediates = built.intermediates
        val root = profile(built.root, Role.ROOT, intermediates.size)
        val path = listOf(leaf) + intermediates + root
        path.zipWithNext().forEach { (child, parent) -> link(child, parent, parent === root) }
        // RFC 5280 section 4.2.1.10: each leaf dNSName is inside a permitted subtree, and in no excluded subtree, of
        // each CA with nameConstraints. libdd-rc applies them on each intermediate and on the pinned root.
        (intermediates + root).forEach { ca ->
            ca.constraints?.let { constraints ->
                leaf.names.forEach { name ->
                    SigningRule.NAME_CONSTRAINTS_PERMITTED.enforce(
                        constraints.permitted?.any { within(name, it) } ?: true
                    )
                    SigningRule.NAME_CONSTRAINTS_PERMITTED.enforce(constraints.excluded.none { within(name, it) })
                }
            }
        }
        SigningRule.LEAF_SITE_HOST.enforce(host in leaf.names)
        val leafCertificate = leaf.certificate
        SigningRule.LEAF_LIFETIME.enforce(
            leafCertificate.notAfter - leafCertificate.notBefore <= MAX_LEAF_LIFETIME_SECONDS
        )
        // RFC 5280 section 4.1.2.5: the validity includes notAfter. webpki does not check the pinned root validity.
        (listOf(leaf) + intermediates).forEach {
            val certificate = it.certificate
            SigningRule.CERTIFICATE_TIME.enforce(
                certificate.notBefore <= window.now && window.now <= certificate.notAfter &&
                    certificate.notBefore <= window.created && window.expires <= certificate.notAfter
            )
        }
        // libdd-rc accepts a serial of 1 to 20 content octets, also 0, a negative one or one with a redundant leading
        // octet (RFC 5280 section 4.1.2.2 asks certificate users to tolerate them).
        path.forEach { SigningRule.CERTIFICATE_SERIAL.enforce(it.certificate.serial.size in 1..MAX_SERIAL_BYTES) }
        val leafKey = SigningCrypto.publicKey(leafCertificate.spki, provider)
            ?: SigningRule.CERTIFICATE_ENCODING.reject()
        // The precomputed anchor, not a hash here: the verifier never uses the Security provider order.
        return ChainResult.Verified(leafKey, built.anchorId)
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
        anchors: List<Anchor>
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
            val issuer = cache[SigningBytes.toHex(current.authorityKeyId)]
            undecoded?.let { if (issuer == null) it.reject() }
            current = profile(issuer ?: SigningRule.KEY_IDENTIFIER.reject(), Role.INTERMEDIATE, intermediates.size)
            intermediates += current
            root = anchorFor(current, anchors)
        }
        return CertificatePath(intermediates, root.certificate, root.anchorId)
    }

    /**
     * Each pinned root that decodes. A root that does not decode is skipped; when none decodes, the first one's
     * failure is the result, as in the reference verifier.
     */
    private fun anchors(roots: List<Pair<PinnedRoot, CertificateParse>>): List<Anchor> {
        val anchors = roots.mapNotNull { (root, parse) ->
            (parse as? CertificateParse.Parsed)?.let { Anchor(it.certificate, root.anchor) }
        }
        if (anchors.isEmpty()) {
            roots.firstNotNullOfOrNull { (_, parse) -> parse as? CertificateParse.Failed }?.rule?.reject()
        }
        return anchors
    }

    /** The first of the [anchors] whose SKI is the AKI of [certificate], or null. */
    private fun anchorFor(certificate: ProfiledCertificate, anchors: List<Anchor>): Anchor? =
        anchors.firstOrNull { anchor ->
            val keyId = anchor.certificate.extensions.subjectKeyId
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

    /** The issuer signature, then the names, of one link. The path guarantees that the AKI is the parent SKI. */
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
    }

    /**
     * The extension and role rules of [certificate], as libdd-rc applies them (`check_profile` of the reference).
     * [index] is the intermediate index, or the root path size.
     */
    @Suppress("CyclomaticComplexMethod") // The profile of each role, in the corpus check order.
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
            // webpki ignores a policy extension that is not critical, as libdd-rc does.
            SigningRule.UNSUPPORTED_CONSTRAINT.enforce(extension.oid !in ExtensionOid.FORBIDDEN || !extension.critical)
            SigningRule.CRITICAL_EXTENSION.enforce(extension.oid in ExtensionOid.KNOWN || !extension.critical)
        }
        val subjectKeyId = extensions.subjectKeyId
        if (extensions.has(ExtensionOid.SUBJECT_KEY_ID)) {
            SigningRule.KEY_IDENTIFIER.enforce(subjectKeyId != null && subjectKeyId.size in KEY_ID_BYTES)
        }
        val authorityKeyId = extensions.authorityKeyId
        if (extensions.has(ExtensionOid.AUTHORITY_KEY_ID)) {
            SigningRule.KEY_IDENTIFIER.enforce(authorityKeyId != null && authorityKeyId.size in KEY_ID_BYTES)
        }
        // libdd-rc applies the nameConstraints of each CA, critical or not, and ignores those of the leaf.
        val constraints = if (role == Role.LEAF) {
            null
        } else {
            extensions.nameConstraints?.let { it.value ?: SigningRule.NAME_CONSTRAINTS.reject() }
        }
        val names = if (role == Role.LEAF) {
            extensions.subjectAltNames?.value ?: SigningRule.LEAF_SAN.reject()
        } else {
            emptyList()
        }
        val purposes = extensions.extendedKeyUsage?.let { it.value ?: ekuRule(role).reject() }
        val basic = extensions.basicConstraints
        when (role) {
            Role.LEAF -> {
                basic?.let {
                    val constraints = it.value ?: SigningRule.LEAF_BASIC_CONSTRAINTS.reject()
                    SigningRule.LEAF_BASIC_CONSTRAINTS.enforce(!constraints.isCa)
                }
                // libdd-rc does not check the keyUsage of the leaf.
                SigningRule.LEAF_EKU.enforce(purposes == null || CODE_SIGNING_EKU in purposes)
            }
            Role.INTERMEDIATE -> {
                // libdd-rc accepts a basicConstraints that is not critical, no path length, and any keyUsage.
                val rule = SigningRule.INTERMEDIATE_BASIC_CONSTRAINTS
                val constraints = basic?.value ?: rule.reject()
                rule.enforce(constraints.isCa)
                val pathLength = constraints.pathLength
                SigningRule.INTERMEDIATE_PATH_LENGTH.enforce(pathLength == null || pathLength in index..MAX_PATH_LENGTH)
                SigningRule.INTERMEDIATE_EKU.enforce(purposes == null || CODE_SIGNING_EKU in purposes)
            }
            // libdd-rc does not check the basicConstraints or the EKU of the pinned root.
            Role.ROOT -> Unit
        }
        // Every certificate, the pinned root included, needs an SKI and an AKI keyIdentifier, as libdd-rc requires.
        return ProfiledCertificate(
            certificate = certificate,
            subjectKeyId = subjectKeyId ?: SigningRule.KEY_IDENTIFIER.reject(),
            authorityKeyId = authorityKeyId ?: SigningRule.KEY_IDENTIFIER.reject(),
            names = names,
            constraints = constraints
        )
    }

    private fun ekuRule(role: Role): SigningRule = when (role) {
        Role.LEAF -> SigningRule.LEAF_EKU
        Role.INTERMEDIATE -> SigningRule.INTERMEDIATE_EKU
        Role.ROOT -> SigningRule.ROOT_EKU
    }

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

        // id-kp-codeSigning 1.3.6.1.5.5.7.3.3.
        private const val CODE_SIGNING_EKU = "2b06010505070303"

        /**
         * [name] is inside [subtree], as webpki reads it: an empty subtree has every name, a subtree that starts with a
         * dot has the names below it, and another subtree has itself and the names below it.
         */
        private fun within(name: String, subtree: String): Boolean = when {
            subtree.isEmpty() -> true
            subtree.startsWith(".") -> name.endsWith(subtree)
            else -> name == subtree || name.endsWith(".$subtree")
        }
    }
}
