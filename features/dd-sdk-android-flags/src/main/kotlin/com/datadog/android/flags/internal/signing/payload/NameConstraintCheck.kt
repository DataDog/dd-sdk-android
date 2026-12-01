/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/**
 * Name constraint check. This is a port of `rustls-webpki` 0.103
 * `subject_name::check_name_constraints`, with one difference: webpki matches iPAddress
 * constraints, and this code rejects an IP SAN under any iPAddress constraint.
 */
internal object NameConstraintCheck {

    /** Returns null if [cert] conforms to [constraints], or the reason it does not. */
    fun check(cert: ParsedCertificate, constraints: NameConstraints, budget: IntArray): Pair<RejectKind, String>? {
        for (name in cert.subjectAltNames) {
            conforms(name, constraints, budget)?.let { return it }
        }
        // webpki also checks the subject as a directoryName.
        return conforms(DIRECTORY_NAME, constraints, budget)
    }

    private val DIRECTORY_NAME = GeneralName(GeneralName.DIRECTORY, ByteArray(0))
    private val FAIL_CLOSED_TAGS = setOf(GeneralName.DIRECTORY, GeneralName.URI, GeneralName.IP)

    private fun conforms(name: GeneralName, constraints: NameConstraints, budget: IntArray): Pair<RejectKind, String>? {
        val violation = RejectKind.NAME_CONSTRAINT to "a certificate name is outside an issuer name constraint"
        for ((permitted, subtrees) in listOf(true to constraints.permitted, false to constraints.excluded)) {
            if (subtrees == null) continue
            var hasMatch = false
            var hasMismatch = false
            for (base in subtrees) {
                if (--budget[0] < 0) return RejectKind.CHAIN_WALK_LIMITS to "too many name constraint comparisons"
                val matches: Boolean = when {
                    name.tag != base.tag -> continue
                    name.tag == GeneralName.DNS -> try {
                        val role = if (permitted) {
                            DnsNames.Role.CONSTRAINT_PERMITTED
                        } else {
                            DnsNames.Role.CONSTRAINT_EXCLUDED
                        }
                        DnsNames.matchesConstraint(name.value, base.value, role)
                    } catch (e: DnsNames.MalformedException) {
                        return RejectKind.CERT_MALFORMED to (e.message ?: "malformed DNS name")
                    }
                    // directoryName, URI and iPAddress constraints are not matched. Fail closed:
                    // no permitted subtree matches, and every excluded subtree matches.
                    name.tag in FAIL_CLOSED_TAGS -> !permitted
                    // Other name forms of the same type: webpki always rejects.
                    else -> return violation
                }
                if (permitted) {
                    if (matches) hasMatch = true else hasMismatch = true
                } else if (matches) {
                    return violation
                }
            }
            if (hasMismatch && !hasMatch) return violation
        }
        return null
    }
}
