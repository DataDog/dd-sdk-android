/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.Locale

/** The hashes of sharding, of SHA-256 conditions and of the configuration ID, over UTF-8 bytes. */
internal object RulesHashes {

    private const val MD5 = "MD5"
    private const val SHA_256 = "SHA-256"
    private const val SHARD_BYTES = 4
    private const val BYTE_MASK = 0xFF
    private const val UNSIGNED_INT_MASK = 0xFFFF_FFFFL

    /**
     * Returns the shard of [value]: the first 4 bytes of `MD5(salt || value)` as an unsigned big-endian integer,
     * modulo [totalShards]. Returns null when the platform has no MD5 digest.
     */
    fun md5Shard(salt: String, value: String, totalShards: Long): Long? {
        val digest = digest(MD5, salt.toByteArray(Charsets.UTF_8), value.toByteArray(Charsets.UTF_8))
        return digest?.let {
            var shard = 0L
            for (index in 0 until SHARD_BYTES) {
                shard = (shard shl Byte.SIZE_BITS) or (it[index].toInt() and BYTE_MASK).toLong()
            }
            (shard and UNSIGNED_INT_MASK) % totalShards
        }
    }

    /**
     * Returns the MD5 digest of the UTF-8 bytes of [value], in lowercase hex, or null when the platform has no MD5
     * digest. The core's configuration ID uses it, as the browser's `getMD5Hash` does.
     */
    fun md5Hex(value: String): String? = digest(MD5, value.toByteArray(Charsets.UTF_8), ByteArray(0))
        ?.joinToString("") { "%02x".format(Locale.US, it) }

    /** Returns `SHA-256(salt || value)`, or null when the platform has no SHA-256 digest. */
    fun saltedSha256(salt: ByteArray, value: ByteArray): ByteArray? = digest(SHA_256, salt, value)

    /**
     * Whether [value] has no unpaired surrogate, so UTF-8 encodes it exactly. Kotlin replaces an unpaired surrogate
     * with `?`, so hashing such a value would give the hash of a different string.
     */
    fun isWellFormed(value: String): Boolean {
        var index = 0
        var isWellFormed = true
        while (isWellFormed && index < value.length) {
            val char = value[index]
            isWellFormed = when {
                char.isHighSurrogate() -> {
                    index++
                    index < value.length && value[index].isLowSurrogate()
                }
                else -> !char.isLowSurrogate()
            }
            index++
        }
        return isWellFormed
    }

    private fun digest(algorithm: String, first: ByteArray, second: ByteArray): ByteArray? = try {
        MessageDigest.getInstance(algorithm).run {
            update(first)
            update(second)
            digest()
        }
    } catch (_: NoSuchAlgorithmException) {
        null
    }
}
