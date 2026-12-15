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

    enum class Role { REFERENCE, PRESENTED, PERMITTED, EXCLUDED }

    private fun Role.isConstraint() = this == Role.PERMITTED || this == Role.EXCLUDED

    private const val DOT = '.'.code.toByte()
    private const val STAR = '*'.code.toByte()

    /** Port of `is_valid_dns_id`. */
    fun isValid(name: ByteArray, role: Role, allowWildcards: Boolean): Boolean {
        if (name.size > 253) return false
        if (name.isEmpty()) return role.isConstraint()
        var dots = 0
        var labelLength = 0
        var allNumeric = false
        var endsHyphen = false
        val wildcard = allowWildcards && name[0] == STAR
        var first = !wildcard
        var pos = 0
        if (wildcard) {
            if (name.size < 3 || name[1] != DOT) return false
            pos = 2
            dots++
        }
        while (pos < name.size) {
            val b = name[pos++].toInt() and 0xFF
            when (b) {
                '-'.code -> {
                    if (labelLength == 0) return false
                    allNumeric = false
                    endsHyphen = true
                    labelLength++
                }
                in '0'.code..'9'.code -> {
                    if (labelLength == 0) allNumeric = true
                    endsHyphen = false
                    labelLength++
                }
                in 'a'.code..'z'.code, in 'A'.code..'Z'.code, '_'.code -> {
                    allNumeric = false
                    endsHyphen = false
                    labelLength++
                }
                '.'.code -> {
                    dots++
                    if (labelLength == 0 && (!role.isConstraint() || !first)) return false
                    if (endsHyphen) return false
                    labelLength = 0
                }
                else -> return false
            }
            if (labelLength > 63) return false
            first = false
        }
        if ((labelLength == 0 && role != Role.REFERENCE) || endsHyphen || allNumeric) return false
        if (wildcard) {
            val labels = if (labelLength == 0) dots else dots + 1
            if (labels < 3) return false
        }
        return true
    }

    /** Port of `presented_id_matches_reference_id`. Null means that a name is malformed. */
    fun matches(presented: ByteArray, reference: ByteArray, role: Role): Boolean? {
        if (!isValid(presented, Role.PRESENTED, true) || !isValid(reference, role, false)) return null
        var p = 0
        var r = 0
        if (role.isConstraint() && presented.size > reference.size) {
            if (reference.isEmpty()) return true
            if (reference[0] == DOT) {
                p = presented.size - reference.size
            } else {
                p = presented.size - reference.size - 1
                if (presented[p] != DOT) return false
                p++
            }
        }
        // A wildcard label matches exactly one reference label.
        if (p < presented.size && presented[p] == STAR && role != Role.PERMITTED) {
            p++
            while (true) {
                if (r >= reference.size) return false
                r++
                if (r < reference.size && reference[r] == DOT) break
            }
        }
        while (true) {
            if (p >= presented.size || r >= reference.size) return false
            val pb = presented[p++]
            val rb = reference[r++]
            if (lower(pb) != lower(rb)) return false
            if (p >= presented.size) {
                // A presented ID must not be absolute.
                if (pb == DOT) return null
                break
            }
        }
        // A relative presented ID matches an absolute reference ID.
        if (!role.isConstraint() && reference.size - r == 1 && reference[r] == DOT) return true
        return r >= reference.size
    }

    private fun lower(b: Byte): Byte = if (b in 'A'.code.toByte()..'Z'.code.toByte()) (b + 32).toByte() else b
}
