/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/**
 * DNS name rules. This is a port of `rustls-webpki` 0.103 `subject_name/dns_name.rs`,
 * which libdd-rc uses. Only the parts that this verifier needs are ported.
 */
internal object DnsNames {

    enum class Role { REFERENCE, PRESENTED, CONSTRAINT_PERMITTED, CONSTRAINT_EXCLUDED }

    class MalformedException(message: String) : Exception(message)

    private fun Role.isConstraint() = this == Role.CONSTRAINT_PERMITTED || this == Role.CONSTRAINT_EXCLUDED

    /** Port of `is_valid_dns_id`. */
    fun isValid(name: ByteArray, role: Role, allowWildcards: Boolean): Boolean {
        if (name.size > 253) return false
        if (role.isConstraint() && name.isEmpty()) return true
        if (name.isEmpty()) return false

        var pos = 0
        var dotCount = 0
        var labelLength = 0
        var labelIsAllNumeric = false
        var labelEndsWithHyphen = false

        val isWildcard = allowWildcards && name[0] == '*'.code.toByte()
        var isFirstByte = !isWildcard
        if (isWildcard) {
            if (name.size < 2 || name[1] != '.'.code.toByte()) return false
            pos = 2
            dotCount++
            if (pos >= name.size) return false
        }

        while (true) {
            val b = name[pos++].toInt() and 0xFF
            when {
                b == '-'.code -> {
                    if (labelLength == 0) return false
                    labelIsAllNumeric = false
                    labelEndsWithHyphen = true
                    labelLength++
                    if (labelLength > 63) return false
                }
                b in '0'.code..'9'.code -> {
                    if (labelLength == 0) labelIsAllNumeric = true
                    labelEndsWithHyphen = false
                    labelLength++
                    if (labelLength > 63) return false
                }
                b in 'a'.code..'z'.code || b in 'A'.code..'Z'.code || b == '_'.code -> {
                    labelIsAllNumeric = false
                    labelEndsWithHyphen = false
                    labelLength++
                    if (labelLength > 63) return false
                }
                b == '.'.code -> {
                    dotCount++
                    if (labelLength == 0 && (!role.isConstraint() || !isFirstByte)) return false
                    if (labelEndsWithHyphen) return false
                    labelLength = 0
                }
                else -> return false
            }
            isFirstByte = false
            if (pos >= name.size) break
        }

        if (labelLength == 0 && role != Role.REFERENCE) return false
        if (labelEndsWithHyphen) return false
        if (labelIsAllNumeric) return false
        if (isWildcard) {
            val labelCount = if (labelLength == 0) dotCount else dotCount + 1
            if (labelCount < 3) return false
        }
        return true
    }

    /**
     * Port of `presented_id_matches_reference_id` for the name constraint roles.
     * @throws MalformedException if the presented name or the constraint is not valid.
     */
    fun matchesConstraint(presented: ByteArray, constraint: ByteArray, role: Role): Boolean {
        require(role.isConstraint())
        if (!isValid(presented, Role.PRESENTED, allowWildcards = true)) {
            throw MalformedException("malformed DNS name in certificate")
        }
        if (!isValid(constraint, role, allowWildcards = false)) {
            throw MalformedException("malformed DNS name constraint")
        }

        var p = 0
        var r = 0
        if (presented.size > constraint.size) {
            if (constraint.isEmpty()) return true
            if (constraint[0] == '.'.code.toByte()) {
                p = presented.size - constraint.size
            } else {
                p = presented.size - constraint.size - 1
                if (presented[p++] != '.'.code.toByte()) return false
            }
        }

        if (p < presented.size && presented[p] == '*'.code.toByte() && role != Role.CONSTRAINT_PERMITTED) {
            p++
            while (true) {
                if (r >= constraint.size) return false
                r++
                if (r < constraint.size && constraint[r] == '.'.code.toByte()) break
            }
        }

        while (true) {
            if (p >= presented.size || r >= constraint.size) return false
            val pb = presented[p++]
            val rb = constraint[r++]
            if (lower(pb) != lower(rb)) return false
            if (p >= presented.size) {
                if (pb == '.'.code.toByte()) throw MalformedException("malformed DNS name in certificate")
                break
            }
        }
        // For the constraint roles, webpki does not allow a trailing dot here.
        return r >= constraint.size
    }

    /** ASCII case-insensitive equality. The pin compares names this way. */
    fun equalsIgnoreAsciiCase(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) if (lower(a[i]) != lower(b[i])) return false
        return true
    }

    private fun lower(b: Byte): Byte = if (b in 'A'.code.toByte()..'Z'.code.toByte()) (b + 32).toByte() else b
}
