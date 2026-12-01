/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/**
 * `rc.x509.signature.v1.DetachedSignature { bytes cert_id = 1; bytes signature = 2; }`.
 *
 * The parser is stricter than a general protobuf parser:
 * - Fields 1 and 2 must be length-delimited and must occur at most one time each.
 * - Both fields must be present.
 * - Unknown fields of wire types 0, 1, 2 and 5 are skipped. Groups are rejected.
 * - A varint must have at most 10 bytes and must fit in 64 bits.
 */
internal class DetachedSignature(val certId: ByteArray, val signature: ByteArray) {

    companion object {
        /** No valid envelope is near this size. A larger input is rejected before parsing. */
        const val MAX_ENVELOPE_BYTES = 4096

        /** Parses [bytes], or returns an error message. */
        fun parse(bytes: ByteArray): Pair<DetachedSignature?, String?> {
            if (bytes.size > MAX_ENVELOPE_BYTES) return null to "envelope is larger than $MAX_ENVELOPE_BYTES bytes"
            var certId: ByteArray? = null
            var signature: ByteArray? = null
            var pos = 0
            while (pos < bytes.size) {
                val (key, afterKey) = readVarint(bytes, pos) ?: return null to "bad varint in field key at $pos"
                pos = afterKey
                val field = key ushr 3
                val wireType = (key and 7).toInt()
                if (field == 0L || field > 0x1FFFFFFFL) return null to "bad field number $field"
                when (wireType) {
                    0 -> pos = (readVarint(bytes, pos) ?: return null to "bad varint value").second
                    1 -> pos = skip(bytes, pos, 8) ?: return null to "truncated fixed64"
                    5 -> pos = skip(bytes, pos, 4) ?: return null to "truncated fixed32"
                    2 -> {
                        val (len, afterLen) = readVarint(bytes, pos) ?: return null to "bad varint length"
                        if (len < 0 || len > bytes.size - afterLen) return null to "length $len is out of bounds"
                        val value = bytes.copyOfRange(afterLen, afterLen + len.toInt())
                        pos = afterLen + len.toInt()
                        when (field) {
                            1L -> {
                                if (certId != null) return null to "duplicate cert_id"
                                certId = value
                            }
                            2L -> {
                                if (signature != null) return null to "duplicate signature"
                                signature = value
                            }
                        }
                    }
                    else -> return null to "unsupported wire type $wireType"
                }
                if (wireType != 2 && (field == 1L || field == 2L)) return null to "field $field has wire type $wireType"
            }
            val id = certId ?: return null to "missing cert_id"
            val sig = signature ?: return null to "missing signature"
            return DetachedSignature(id, sig) to null
        }

        /** Returns the value and the next offset, or null for a bad or truncated varint. */
        private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int>? {
            var result = 0L
            var pos = start
            for (i in 0 until 10) {
                if (pos >= bytes.size) return null
                val b = bytes[pos++].toInt() and 0xFF
                // The 10th byte can hold only the top bit of a 64-bit value.
                if (i == 9 && b > 1) return null
                result = result or ((b and 0x7F).toLong() shl (7 * i))
                if (b and 0x80 == 0) return result to pos
            }
            return null
        }

        private fun skip(bytes: ByteArray, pos: Int, count: Int): Int? =
            if (bytes.size - pos >= count) pos + count else null
    }
}
