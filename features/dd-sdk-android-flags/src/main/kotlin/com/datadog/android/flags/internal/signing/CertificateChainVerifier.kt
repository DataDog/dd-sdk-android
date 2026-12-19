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
     * A sent certificate that is not on the path gets only the read of libdd-rc and the SKI and AKI checks. [now] is the device clock, and [created] and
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
     * and AKI keyIdentifier. [altNames] are the SAN entries, not decoded: webpki decodes them only for the name
     * constraints of a CA above and for the leaf site host. [constraints] are the nameConstraints of a CA.
     */
    private class ProfiledCertificate(
        val certificate: ParsedCertificate,
        val subjectKeyId: ByteArray,
        val authorityKeyId: ByteArray,
        val altNames: List<SigningDer>,
        val constraints: NameConstraints?
    )

    /**
     * The intermediates from the leaf to [root], in path order, and their DER in [intermediateBytes]. [anchorId] is the
     * precomputed anchor of [root].
     */
    private class CertificatePath(
        val intermediates: List<ProfiledCertificate>,
        val intermediateBytes: List<ByteArray>,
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
        val built = buildPath(leafBytes, leaf, chainBytes, anchors(roots))
        val intermediates = built.intermediates
        val root = profile(built.root, Role.ROOT, intermediates.size)
        val path = listOf(leaf) + intermediates + root
        path.zipWithNext().forEach { (child, parent) -> link(child, parent, parent === root) }
        nameConstraints(leaf, intermediates, root)
        siteHost(leaf, host)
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
        // libdd-rc reads every sent entry before it builds the path, and one read error rejects the whole cert push
        // (rc-x509-client `DeferredVerifierState::add_certs`). So an entry that is not on the path, or that a later
        // entry replaced, must pass that read and have an SKI and an AKI keyIdentifier of 16 to 64 bytes.
        chainBytes.filter { bytes -> built.intermediateBytes.none { it.contentEquals(bytes) } }.forEach {
            SigningRule.KEY_IDENTIFIER.enforce(SigningCertificateParser.cacheKeyId(it) != null)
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
     * libdd-rc reads each sent certificate ([SigningCertificateParser.cacheKeyId]) and caches it by its SKI; a later
     * one replaces an earlier one with the same SKI, and a byte-identical copy of the leaf is the leaf itself. From
     * the leaf, it follows each AKI to the cached certificate with that SKI, until an AKI is the SKI of the pinned
     * root. So the sent order does not matter, and a copy of the root in the chain is not used. The full parse and the
     * profile apply only on the path. A sent certificate that fails the read fails here only when the path needs it.
     */
    private fun buildPath(
        leafBytes: ByteArray,
        leaf: ProfiledCertificate,
        chainBytes: List<ByteArray>,
        anchors: List<Anchor>
    ): CertificatePath {
        val cache = mutableMapOf<String, ByteArray>()
        var undecoded: SigningRule? = null
        chainBytes.filterNot { it.contentEquals(leafBytes) }.forEach { bytes ->
            try {
                SigningCertificateParser.cacheKeyId(bytes)?.let { cache[SigningBytes.toHex(it)] = bytes }
            } catch (exception: SigningCheckException) {
                if (undecoded == null) undecoded = exception.rule
            }
        }
        // libdd-rc selects the leaf by its SKI, so no cached certificate can have it.
        SigningRule.KEY_IDENTIFIER.enforce(SigningBytes.toHex(leaf.subjectKeyId) !in cache)
        val intermediates = mutableListOf<ProfiledCertificate>()
        val intermediateBytes = mutableListOf<ByteArray>()
        var current = leaf
        var root = anchorFor(current, anchors)
        while (root == null) {
            SigningRule.CHAIN_COUNT.enforce(intermediates.size < MAX_INTERMEDIATES)
            val issuer = cache[SigningBytes.toHex(current.authorityKeyId)]
            undecoded?.let { if (issuer == null) it.reject() }
            val bytes = issuer ?: SigningRule.KEY_IDENTIFIER.reject()
            current = profile(SigningCertificateParser.parse(bytes), Role.INTERMEDIATE, intermediates.size)
            intermediates += current
            intermediateBytes += bytes
            root = anchorFor(current, anchors)
        }
        return CertificatePath(intermediates, intermediateBytes, root.certificate, root.anchorId)
    }

    /**
     * RFC 5280 section 4.2.1.10, as webpki applies it: the nameConstraints of each intermediate and of the pinned
     * root apply to each certificate below it on the path, to each SAN entry and to the subject, a directoryName. A
     * SAN entry with an unknown tag is a reject. webpki skips a malformed leaf dNSName, except under a dNSName
     * subtree.
     */
    private fun nameConstraints(
        leaf: ProfiledCertificate,
        intermediates: List<ProfiledCertificate>,
        root: ProfiledCertificate
    ) {
        (intermediates + root).forEachIndexed { index, ca ->
            val constraints = ca.constraints ?: return@forEachIndexed
            (listOf(leaf) + intermediates.take(index)).forEachIndexed { position, certificate ->
                val names = certificate.altNames.map {
                    GeneralName.of(it) ?: SigningRule.NAME_CONSTRAINTS_PERMITTED.reject()
                } + GeneralName.Directory
                if (position == 0 && constraints.hasDnsSubtree) {
                    SigningRule.LEAF_SAN.enforce(
                        names.all {
                            it !is GeneralName.Dns ||
                                DnsName.isValid(it.name.toByteArray(Charsets.ISO_8859_1), constraint = false)
                        }
                    )
                }
                SigningRule.NAME_CONSTRAINTS_PERMITTED.enforce(names.all { constraints.permits(it) })
            }
        }
    }

    /**
     * One leaf SAN dNSName equals [host]. The entries are read in order until that one, and an entry with an unknown
     * tag before it is a reject, as in webpki. A wildcard entry does not match (an SDK rule).
     */
    private fun siteHost(leaf: ProfiledCertificate, host: String) {
        leaf.altNames.forEach { entry ->
            val name = GeneralName.of(entry) ?: SigningRule.LEAF_SITE_HOST.reject()
            if (name is GeneralName.Dns && name.name == host) return
        }
        SigningRule.LEAF_SITE_HOST.reject()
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
        extensionRules(extensions.all, role)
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
        val altName = extensions.subjectAltName
        if (role == Role.LEAF) {
            SigningRule.LEAF_SAN.enforce(altName?.tag == DerTag.SEQUENCE && altName.children.isNotEmpty())
        }
        val purposes = extensions.extendedKeyUsage?.let {
            SigningRule.CERTIFICATE_ENCODING.enforce(it.isStrictDer)
            it.value ?: ekuRule(role).reject()
        }
        val basic = extensions.basicConstraints?.let {
            SigningRule.CERTIFICATE_ENCODING.enforce(it.isStrictDer)
            it.value
        }
        when (role) {
            Role.LEAF -> {
                extensions.basicConstraints?.let {
                    val constraints = basic ?: SigningRule.LEAF_BASIC_CONSTRAINTS.reject()
                    // webpki reads a pathLen as one octet, also for the leaf.
                    val pathLength = constraints.pathLength
                    SigningRule.LEAF_BASIC_CONSTRAINTS.enforce(
                        !constraints.isCa && (pathLength == null || pathLength <= MAX_PATH_LENGTH)
                    )
                }
                // libdd-rc does not check the keyUsage of the leaf.
                SigningRule.LEAF_EKU.enforce(purposes == null || CODE_SIGNING_EKU in purposes)
            }
            Role.INTERMEDIATE -> {
                // libdd-rc accepts a basicConstraints that is not critical, no path length, and any keyUsage.
                val rule = SigningRule.INTERMEDIATE_BASIC_CONSTRAINTS
                val constraints = basic ?: rule.reject()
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
            altNames = altName?.children.orEmpty(),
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
         * The rules of each extension: at most once, a value that libdd-rc can read, and its value type. Except for
         * the root: no critical policy extension, and no critical extension that webpki does not understand. webpki
         * ignores a policy extension that is not critical, as libdd-rc does, and it does not check the extensions of
         * a trust anchor.
         */
        private fun extensionRules(extensions: List<CertificateExtension>, role: Role) {
            val seen = mutableSetOf<String>()
            extensions.forEach { extension ->
                SigningRule.CERTIFICATE_ENCODING.enforce(seen.add(extension.oid))
                SigningRule.CERTIFICATE_ENCODING.enforce(extension.isReadable && hasValueType(extension, role))
                if (role != Role.ROOT) {
                    SigningRule.UNSUPPORTED_CONSTRAINT.enforce(
                        extension.oid !in ExtensionOid.FORBIDDEN || !extension.critical
                    )
                    SigningRule.CRITICAL_EXTENSION.enforce(
                        extension.oid in ExtensionOid.UNDERSTOOD || !extension.critical
                    )
                }
            }
        }

        /**
         * The value type that webpki and x509-parser require: a BIT STRING for a keyUsage, a SEQUENCE for the SAN of a
         * CA and for the nameConstraints of the leaf, and an OCTET STRING for a timestamp list.
         * [SigningCertificateParser] checks the cRLDistributionPoints SEQUENCE.
         */
        private fun hasValueType(extension: CertificateExtension, role: Role): Boolean {
            val tag = extension.node?.tag
            return when (extension.oid) {
                ExtensionOid.KEY_USAGE -> tag == DerTag.BIT_STRING
                ExtensionOid.SUBJECT_ALT_NAME -> role == Role.LEAF || tag == DerTag.SEQUENCE
                ExtensionOid.NAME_CONSTRAINTS -> role != Role.LEAF || tag == DerTag.SEQUENCE
                ExtensionOid.SCT_LIST -> tag == DerTag.OCTET_STRING
                else -> true
            }
        }
    }
}
