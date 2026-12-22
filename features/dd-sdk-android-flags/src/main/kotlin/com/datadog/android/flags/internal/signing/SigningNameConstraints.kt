/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

/**
 * A GeneralName (RFC 5280 §4.2.1.6) as webpki reads it. webpki reads the content of a dNSName and of an iPAddress
 * only. The reference is `general_name` of ffe-system-test-data `ci/response_signing_certificates.py`.
 */
internal sealed class GeneralName {

    /** A dNSName, in ASCII lowercase. It is not checked: [DnsName.isValid] checks it where webpki checks it. */
    class Dns(val name: String) : GeneralName()

    class IpAddress(val address: ByteArray) : GeneralName()

    object Directory : GeneralName()

    object Uri : GeneralName()

    /** An otherName, rfc822Name, x400Address, ediPartyName or registeredID. [tag] is the tag number. */
    class Unsupported(val tag: Int) : GeneralName()

    companion object {
        private const val OTHER_NAME = 0xa0
        private const val RFC822_NAME = 0x81
        private const val DNS_NAME = 0x82
        private const val X400_ADDRESS = 0xa3
        private const val DIRECTORY_NAME = 0xa4
        private const val EDI_PARTY_NAME = 0xa5
        private const val URI = 0x86
        private const val IP_ADDRESS = 0x87
        private const val REGISTERED_ID = 0x88
        private const val TAG_NUMBER_MASK = 0x1f
        private val UNSUPPORTED = setOf(OTHER_NAME, RFC822_NAME, X400_ADDRESS, EDI_PARTY_NAME, REGISTERED_ID)

        /** The name in [node], or null for an unknown tag: webpki then rejects the chain (`BadDer`). */
        fun of(node: SigningDer): GeneralName? = when (node.tag) {
            DNS_NAME -> Dns(DnsName.lowercase(node.value()))
            IP_ADDRESS -> IpAddress(node.value())
            DIRECTORY_NAME -> Directory
            URI -> Uri
            in UNSUPPORTED -> Unsupported(node.tag and TAG_NUMBER_MASK)
            else -> null
        }
    }
}

/**
 * The subtrees of a nameConstraints, as webpki reads them. [permitted] and [excluded] are null when the part is
 * absent.
 */
internal class NameConstraints(val permitted: List<GeneralName>?, val excluded: List<GeneralName>?) {

    /** True if a permitted or an excluded subtree is a dNSName. */
    val hasDnsSubtree: Boolean
        get() = (permitted.orEmpty() + excluded.orEmpty()).any { it is GeneralName.Dns }

    /**
     * True if [name] conforms to these constraints, as webpki `check_presented_id_conforms_to_constraints` checks
     * it. A subtree constrains only the names of its own type. When the permitted subtrees have a name of that type,
     * one of them has [name]. No excluded subtree has [name]. A directoryName or URI subtree has every name of its
     * type, and a permitted one has none. A subtree of an unsupported type rejects every name of that type. A
     * malformed name or subtree gives false.
     */
    @Suppress("ReturnCount") // Each early return is a reject of webpki.
    fun permits(name: GeneralName): Boolean {
        for ((subtrees, excluded) in listOf(permitted to false, this.excluded to true)) {
            if (subtrees == null) continue
            var matched = false
            var mismatched = false
            for (subtree in subtrees) {
                val inside = inside(name, subtree, excluded) ?: return false
                if (excluded && inside == Inside.YES) return false
                if (!excluded) {
                    matched = matched || inside == Inside.YES
                    mismatched = mismatched || inside == Inside.NO
                }
            }
            if (mismatched && !matched) return false
        }
        return true
    }

    private enum class Inside { YES, NO, OTHER_TYPE }

    /** Where [name] is relative to [subtree], or null when webpki rejects the chain. */
    private fun inside(name: GeneralName, subtree: GeneralName, excluded: Boolean): Inside? = when {
        name is GeneralName.Dns && subtree is GeneralName.Dns ->
            DnsName.inside(name.name, subtree.name, excluded)?.let { if (it) Inside.YES else Inside.NO }
        name is GeneralName.IpAddress && subtree is GeneralName.IpAddress ->
            IpRange.inside(name.address, subtree.address)?.let { if (it) Inside.YES else Inside.NO }
        (name is GeneralName.Directory && subtree is GeneralName.Directory) ||
            (name is GeneralName.Uri && subtree is GeneralName.Uri) -> if (excluded) Inside.YES else Inside.NO
        name is GeneralName.Unsupported && subtree is GeneralName.Unsupported ->
            if (name.tag == subtree.tag) null else Inside.OTHER_TYPE
        else -> Inside.OTHER_TYPE
    }

    companion object {
        private const val PERMITTED_SUBTREES = 0xa0
        private const val EXCLUDED_SUBTREES = 0xa1

        /**
         * The nameConstraints in [node], as webpki reads it: `[0]` permittedSubtrees at most once and first, `[1]`
         * excludedSubtrees at most once, and nothing else. Each GeneralSubtree has a base and no minimum or maximum.
         * A dNSName base has the subtree syntax of [DnsName.isValid]. A failure is [SigningRule.NAME_CONSTRAINTS].
         */
        fun read(node: SigningDer): NameConstraints {
            val parts = node.children.toMutableList()
            val permitted = subtrees(parts, PERMITTED_SUBTREES)
            val excluded = subtrees(parts, EXCLUDED_SUBTREES)
            SigningRule.NAME_CONSTRAINTS.enforce(node.tag == DerTag.SEQUENCE && parts.isEmpty())
            return NameConstraints(permitted, excluded)
        }

        private fun subtrees(parts: MutableList<SigningDer>, tag: Int): List<GeneralName>? {
            if (parts.firstOrNull()?.tag != tag) return null
            return parts.removeAt(0).children.map { subtree ->
                SigningRule.NAME_CONSTRAINTS.enforce(
                    subtree.tag == DerTag.SEQUENCE && subtree.children.size == 1
                )
                val base = subtree.children[0]
                val name = GeneralName.of(base) ?: SigningRule.NAME_CONSTRAINTS.reject()
                if (name is GeneralName.Dns) {
                    SigningRule.NAME_CONSTRAINTS.enforce(DnsName.isValid(base.value(), constraint = true))
                }
                name
            }
        }
    }
}

/** The dNSName rules of webpki. The references are `valid_dns_name` and `dns_inside` of the corpus. */
internal object DnsName {

    private const val MAX_LENGTH = 253
    private const val MAX_ASCII = 0x7f
    private const val BYTE_MASK = 0xff
    private const val CASE_BIT = 0x20
    private const val WILDCARD_PREFIX = "*."
    private const val DOT = '.'.code.toByte()
    private const val STAR = '*'.code.toByte()

    // A DNS label as webpki reads it: 1 to 63 letters, digits, hyphens and `_`, with no hyphen first or last.
    // Compiled on the first name check, not when the class loads.
    private val LABEL by lazy {
        Regex("[A-Za-z0-9_]([A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?")
    }

    /** [value] with each ASCII uppercase letter in lowercase, one character for each byte. */
    fun lowercase(value: ByteArray): String = String(
        CharArray(value.size) { index ->
            val octet = value[index].toInt() and BYTE_MASK
            (if (octet in 'A'.code..'Z'.code) octet or CASE_BIT else octet).toChar()
        }
    )

    /**
     * True if [raw] is a dNSName as webpki reads it: at most 253 ASCII bytes, labels in the [LABEL] syntax separated
     * by dots, and a last label that is not only digits. A leaf SAN entry can start with a `*` label, followed by at
     * least two labels. A [constraint] subtree cannot, but it can be empty (every name) or start with a dot (the
     * names below it).
     */
    fun isValid(raw: ByteArray, constraint: Boolean): Boolean {
        @Suppress("UnsafeThirdPartyFunctionCall") // ByteArray.all only reads the array; the predicate cannot throw.
        if (raw.size > MAX_LENGTH || !raw.all { it.toInt() and BYTE_MASK <= MAX_ASCII }) return false
        val text = raw.toString(Charsets.US_ASCII)
        val wildcard = !constraint && text.startsWith(WILDCARD_PREFIX)
        val labels = when {
            constraint -> text.removePrefix(".")
            wildcard -> text.removePrefix(WILDCARD_PREFIX)
            else -> text
        }.split('.')
        val minimum = if (wildcard) 2 else 1
        val numeric = labels.lastOrNull().orEmpty().all { it in '0'..'9' }
        return (constraint && text.isEmpty()) ||
            (labels.size >= minimum && !numeric && labels.all { it.matches(LABEL) })
    }

    /**
     * True if the presented [name] is inside the [subtree], both in ASCII lowercase, as webpki matches them: an empty
     * subtree has every name, `.x` has the names below x, and `x` has x and the names below it. A wildcard name `*.x`
     * is inside a permitted subtree only when every name that it covers is inside it. It is inside an [excluded]
     * subtree when one name that it covers is inside it (CVE-2025-61727). Null when the name or the subtree is
     * malformed: webpki then rejects the chain.
     */
    @Suppress("ReturnCount", "CyclomaticComplexMethod") // A direct port of the webpki byte walk.
    fun inside(name: String, subtree: String, excluded: Boolean): Boolean? {
        val presented = name.toByteArray(Charsets.ISO_8859_1)
        val reference = subtree.toByteArray(Charsets.ISO_8859_1)
        if (!isValid(presented, constraint = false) || !isValid(reference, constraint = true)) return null
        var p = 0
        var r = 0
        if (presented.size > reference.size) {
            if (reference.isEmpty()) return true
            if (reference[0] == DOT) {
                p = presented.size - reference.size
            } else {
                p = presented.size - reference.size - 1
                if (presented[p] != DOT) return false
                p++
            }
        }
        if (excluded && p < presented.size && presented[p] == STAR) {
            // The wildcard label covers one label of the subtree: skip it.
            p++
            while (true) {
                if (r == reference.size) return false
                r++
                if (r < reference.size && reference[r] == DOT) break
            }
        }
        while (p < presented.size) {
            val octet = presented[p++]
            if (r == reference.size || reference[r] != octet) return false
            r++
            if (p == presented.size && octet == DOT) return null
        }
        return r == reference.size
    }
}

/** The iPAddress rule of webpki. The reference is `ip_inside` of the corpus. */
internal object IpRange {

    private const val IPV4 = 4
    private const val IPV6 = 16
    private const val BYTE_MASK = 0xff

    /**
     * True if [address] is in the [subtree] range: a 4-byte address and an 8-byte range (or 16 and 32 bytes). An
     * address of the other family is not in the range. Null for another length or a mask that is not contiguous:
     * webpki then rejects the chain.
     */
    @Suppress("ReturnCount") // Each early return is a webpki verdict.
    fun inside(address: ByteArray, subtree: ByteArray): Boolean? {
        val sizes = address.size to subtree.size
        if (sizes == IPV4 to 2 * IPV6 || sizes == IPV6 to 2 * IPV4) return false
        if (sizes != IPV4 to 2 * IPV4 && sizes != IPV6 to 2 * IPV6) return null
        var seenZeroBit = false
        for (index in address.indices) {
            val mask = subtree[address.size + index].toInt() and BYTE_MASK
            // A contiguous mask octet is ones and then zeros: its complement is zeros and then ones.
            val complement = mask.inv() and BYTE_MASK
            if (complement and (complement + 1) != 0 || (seenZeroBit && mask != 0)) return null
            seenZeroBit = seenZeroBit || mask != BYTE_MASK
            // As in webpki, the first octet outside the range ends the check, before the masks after it.
            if ((address[index].toInt() xor subtree[index].toInt()) and mask != 0) return false
        }
        return true
    }
}
