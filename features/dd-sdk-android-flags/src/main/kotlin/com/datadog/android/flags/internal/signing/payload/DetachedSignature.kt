/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/**
 * `rc.x509.signature.v1.DetachedSignature { bytes cert_id = 1; bytes signature = 2; }`,
 * decoded with the prost rules that libdd-rc uses:
 * - A repeated field keeps the last value. A missing field is empty.
 * - Unknown fields are skipped, also groups (wire types 3 and 4), up to the prost recursion limit.
 * - Fields 1 and 2 must be length-delimited.
 * - A varint has at most 10 bytes and fits in 64 bits. A key must fit in 32 bits, with a field number of 1 or more.
 */
internal class DetachedSignature(val certId: ByteArray, val signature: ByteArray) {

    companion object {
        /** prost `RECURSION_LIMIT`. */
        private const val RECURSION_LIMIT = 100

        /** Decodes [bytes], or returns null. */
        fun parse(bytes: ByteArray): DetachedSignature? {
            val r = Cursor(bytes)
            var certId = ByteArray(0)
            var signature = ByteArray(0)
            while (r.pos < bytes.size) {
                val (field, wire) = r.key() ?: return null
                when {
                    (field == 1L || field == 2L) && wire == 2 -> {
                        val v = r.bytes() ?: return null
                        if (field == 1L) certId = v else signature = v
                    }
                    field == 1L || field == 2L -> return null
                    else -> if (!r.skip(field, wire, 0)) return null
                }
            }
            return DetachedSignature(certId, signature)
        }
    }

    private class Cursor(val b: ByteArray) {
        var pos = 0

        fun varint(): Long? {
            var v = 0L
            for (i in 0 until 10) {
                if (pos >= b.size) return null
                val x = b[pos++].toInt() and 0xFF
                // The 10th byte can hold only the top bit of a 64-bit value.
                if (i == 9 && x > 1) return null
                v = v or ((x and 0x7F).toLong() shl (7 * i))
                if (x and 0x80 == 0) return v
            }
            return null
        }

        fun key(): Pair<Long, Int>? {
            val k = varint() ?: return null
            if (k < 0 || k > 0xFFFFFFFFL || k ushr 3 == 0L) return null
            return (k ushr 3) to (k and 7).toInt()
        }

        fun bytes(): ByteArray? {
            val n = varint() ?: return null
            if (n < 0 || n > b.size - pos) return null
            val v = b.copyOfRange(pos, pos + n.toInt())
            pos += n.toInt()
            return v
        }

        fun skip(field: Long, wire: Int, depth: Int): Boolean {
            when (wire) {
                0 -> varint() ?: return false
                1 -> if (b.size - pos >= 8) pos += 8 else return false
                5 -> if (b.size - pos >= 4) pos += 4 else return false
                2 -> bytes() ?: return false
                3 -> {
                    if (depth >= RECURSION_LIMIT) return false
                    while (true) {
                        val (f, w) = key() ?: return false
                        if (w == 4) return f == field
                        if (!skip(f, w, depth + 1)) return false
                    }
                }
                else -> return false
            }
            return true
        }
    }
}
