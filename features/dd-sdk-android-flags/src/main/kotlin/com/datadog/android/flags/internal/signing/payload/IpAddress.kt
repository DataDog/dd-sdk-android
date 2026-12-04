/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/**
 * IP address hostnames. libdd-rc `EndpointHostname` accepts an IP address, and webpki then
 * matches it to an iPAddress SAN. This is a port of the `ddrc-thin` `ip` module.
 */
internal object IpAddress {

    /** Parses an IPv4 or IPv6 text address. Returns 4 or 16 bytes, or null. */
    fun parse(s: ByteArray): ByteArray? = if (s.contains(':'.code.toByte())) v6(s) else v4(s)

    private fun v4(s: ByteArray): ByteArray? {
        val out = ByteArray(4)
        var n = 0
        var start = 0
        while (true) {
            var end = start
            while (end < s.size && s[end] != '.'.code.toByte()) end++
            val len = end - start
            if (n == 4 || len == 0 || len > 3 || (len > 1 && s[start] == '0'.code.toByte())) return null
            var v = 0
            for (k in start until end) {
                val d = s[k] - '0'.code.toByte()
                if (d !in 0..9) return null
                v = v * 10 + d
            }
            if (v > 255) return null
            out[n++] = v.toByte()
            if (end >= s.size) break
            start = end + 1
        }
        return if (n == 4) out else null
    }

    private fun v6(s: ByteArray): ByteArray? {
        var gapAt = -1
        for (i in 0 until s.size - 1) {
            if (s[i] == ':'.code.toByte() && s[i + 1] == ':'.code.toByte()) {
                gapAt = i
                break
            }
        }
        val head = if (gapAt >= 0) s.copyOfRange(0, gapAt) else s
        val tail = if (gapAt >= 0) s.copyOfRange(gapAt + 2, s.size) else ByteArray(0)
        val h = groups(head) ?: return null
        val t = groups(tail) ?: return null
        if ((gapAt >= 0 && h.size + t.size > 7) || (gapAt < 0 && h.size != 8)) return null
        val all = IntArray(8)
        for (i in h.indices) all[i] = h[i]
        for (i in t.indices) all[8 - t.size + i] = t[i]
        val out = ByteArray(16)
        for (i in 0 until 8) {
            out[2 * i] = (all[i] ushr 8).toByte()
            out[2 * i + 1] = all[i].toByte()
        }
        return out
    }

    /** The 16-bit groups of a colon-separated list, or null. An empty list has no group. */
    private fun groups(s: ByteArray): IntArray? {
        if (s.isEmpty()) return IntArray(0)
        val out = ArrayList<Int>()
        var start = 0
        while (true) {
            var end = start
            while (end < s.size && s[end] != ':'.code.toByte()) end++
            val len = end - start
            if (out.size == 8 || len == 0 || len > 4) return null
            var v = 0
            for (k in start until end) {
                val c = s[k].toInt() and 0xFF
                val d = when (c) {
                    in '0'.code..'9'.code -> c - '0'.code
                    in 'a'.code..'f'.code -> c - 'a'.code + 10
                    in 'A'.code..'F'.code -> c - 'A'.code + 10
                    else -> return null
                }
                v = (v shl 4) or d
            }
            out.add(v)
            if (end >= s.size) break
            start = end + 1
        }
        return out.toIntArray()
    }

    /**
     * webpki `ip_address::presented_id_matches_constraint`. Null is a malformed name or
     * constraint (`BadDer`, `InvalidNetworkMaskConstraint`).
     */
    fun matchesConstraint(name: ByteArray, constraint: ByteArray): Boolean? {
        if (name.size != 4 && name.size != 16) return null
        if (constraint.size != 8 && constraint.size != 32) return null
        if (name.size * 2 != constraint.size) return false
        // The mask must be a prefix: ones, then zeros.
        var zeros = false
        for (i in name.size until constraint.size) {
            val m = constraint[i].toInt() and 0xFF
            val leadingOnes = Integer.numberOfLeadingZeros(m.inv() and 0xFF) - 24
            val trailingZeros = if (m == 0) 8 else Integer.numberOfTrailingZeros(m)
            if ((zeros && m != 0) || leadingOnes + trailingZeros != 8) return null
            if (m != 0xFF) zeros = true
        }
        for (i in name.indices) {
            val m = constraint[name.size + i].toInt()
            if ((name[i].toInt() xor constraint[i].toInt()) and m and 0xFF != 0) return false
        }
        return true
    }
}
