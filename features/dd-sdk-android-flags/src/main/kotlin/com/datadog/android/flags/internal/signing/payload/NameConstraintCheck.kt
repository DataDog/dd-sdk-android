/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/**
 * GeneralName lists and the name constraint check. This is a port of `rustls-webpki` 0.103
 * `subject_name::check_name_constraints`, which libdd-rc uses.
 */
internal object NameConstraintCheck {

    // GeneralName tags (context-specific, full DER tag byte).
    const val DNS = 0x82
    const val URI = 0x86
    const val IP = 0x87
    const val DIRECTORY = 0xA4
    private val KNOWN_TAGS = setOf(0xA0, 0x81, DNS, 0xA3, DIRECTORY, 0xA5, URI, IP, 0x88)

    /** Thrown for a rejection. */
    class Violation(val kind: RejectKind, message: String) : Exception(message)

    private fun known(gn: Tlv): Tlv {
        if (gn.tag !in KNOWN_TAGS) throw DerException("unknown GeneralName tag")
        return gn
    }

    /** The GeneralNames of a SAN extension value, checked as webpki does. */
    fun generalNames(value: Tlv?): List<Tlv> {
        if (value == null) return emptyList()
        val r = DerReader.single(value, DerReader.SEQUENCE).reader()
        val out = ArrayList<Tlv>()
        while (!r.atEnd()) out.add(known(r.read()))
        return out
    }

    /** The permitted and excluded subtree bases of a NameConstraints extension value. */
    fun parse(value: Tlv): Pair<List<Tlv>?, List<Tlv>?> {
        val r = DerReader.single(value, DerReader.SEQUENCE).reader()
        val permitted = r.readOptional(0xA0)?.let { bases(it) }
        val excluded = r.readOptional(0xA1)?.let { bases(it) }
        r.expectEnd()
        return permitted to excluded
    }

    /** RFC 5280: minimum is 0 and maximum is absent, so DER has only the base. */
    private fun bases(subtrees: Tlv): List<Tlv> {
        val r = subtrees.reader()
        val out = ArrayList<Tlv>()
        while (!r.atEnd()) {
            val sub = r.read(DerReader.SEQUENCE).reader()
            out.add(known(sub.read()))
            sub.expectEnd()
        }
        return out
    }

    /** Checks one name ([tag], [name]) against the constraints. [budget] counts down. */
    fun conforms(tag: Int, name: ByteArray, permitted: List<Tlv>?, excluded: List<Tlv>?, budget: IntArray) {
        for ((isPermitted, subtrees) in listOf(true to permitted, false to excluded)) {
            if (subtrees == null) continue
            var hasMatch = false
            var hasMismatch = false
            for (base in subtrees) {
                if (budget[0] ==
                    0
                ) {
                    throw Violation(RejectKind.CHAIN_WALK_LIMITS, "too many name constraint comparisons")
                }
                budget[0]--
                if (base.tag != tag) continue
                val matches: Boolean = when (tag) {
                    DNS -> DnsNames.matches(
                        name,
                        base.value(),
                        if (isPermitted) DnsNames.Role.PERMITTED else DnsNames.Role.EXCLUDED
                    ) ?: throw Violation(RejectKind.CERT_MALFORMED, "malformed DNS name or DNS name constraint")
                    IP -> IpAddress.matchesConstraint(name, base.value())
                        ?: throw Violation(RejectKind.CERT_MALFORMED, "malformed iPAddress name or constraint")
                    // directoryName and URI constraints are not matched. Fail closed: no
                    // permitted subtree matches, and every excluded subtree matches.
                    DIRECTORY, URI -> !isPermitted
                    // Other name forms of the same type: webpki always rejects.
                    else -> throw Violation(RejectKind.NAME_CONSTRAINT, "unsupported name constraint form")
                }
                if (isPermitted) {
                    if (matches) hasMatch = true else hasMismatch = true
                } else if (matches) {
                    throw Violation(RejectKind.NAME_CONSTRAINT, "a certificate name is in an excluded subtree")
                }
            }
            if (hasMismatch && !hasMatch) {
                throw Violation(RejectKind.NAME_CONSTRAINT, "a certificate name is outside the permitted subtrees")
            }
        }
    }
}
