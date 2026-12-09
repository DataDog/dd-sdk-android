/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import androidx.collection.LruCache
import com.google.gson.JsonParseException
import java.security.MessageDigest
import java.util.Locale

/**
 * Returns the key that [flagKey] is stored under: [flagKey] itself without an encoding, its hash with one, or null
 * when the key cannot be encoded.
 */
internal fun FlagKeyObfuscation?.lookupKey(flagKey: String): String? = if (this == null) flagKey else encode(flagKey)

/** Salt validated before lookup hashes are computed. */
// Keep copy() private so callers cannot bypass salt validation.
@ConsistentCopyVisibility
internal data class FlagKeyObfuscation private constructor(val salt: String) {
    @Suppress("UnsafeThirdPartyFunctionCall") // The cache limit is a positive constant.
    private val lookupKeys = LruCache<String, String>(LOOKUP_CACHE_LIMIT)

    fun encode(key: String): String? {
        // Reject unpaired surrogates instead of silently replacing their UTF-8 encoding.
        if (!isWellFormedUnicode(key)) return null
        val cachedKey = lookupKeys[key]
        return cachedKey ?: run {
            @Suppress("UnsafeThirdPartyFunctionCall") // SHA-256 is mandatory on Android.
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("datadog.feature-flags.flag-key.v1\u0000".toByteArray(Charsets.UTF_8))
            @Suppress("UnsafeThirdPartyFunctionCall") // The size is positive; the salt is validated hexadecimal.
            val saltBytes = ByteArray(SALT_BYTES) { salt.substring(it * 2, it * 2 + 2).toInt(HEX_RADIX).toByte() }
            digest.update(saltBytes)
            digest.update(key.toByteArray(Charsets.UTF_8))
            digest.digest().joinToString("") {
                "%02x".format(Locale.US, it)
            }.also {
                lookupKeys.put(key, it)
            }
        }
    }

    internal companion object {
        const val SCHEME = "flag-key-sha256-v1"
        const val CAPABILITY = "assignment-encoding-flag-key-256-v1"
        private const val SALT_BYTES = 16
        private const val HEX_RADIX = 16
        private const val LOOKUP_CACHE_LIMIT = 1024

        @Throws(JsonParseException::class)
        fun fromSalt(salt: String): FlagKeyObfuscation {
            if (!isLowercaseHex(salt, SALT_BYTES)) {
                @Suppress("ThrowingInternalException") // Caught by the response or cache parser.
                throw JsonParseException("Flag-key salt must contain 32 lowercase hexadecimal characters")
            }
            return FlagKeyObfuscation(salt)
        }

        private fun isLowercaseHex(value: String, bytes: Int): Boolean =
            value.length == bytes * 2 && value.all { it in '0'..'9' || it in 'a'..'f' }

        @Suppress("ReturnCount")
        private fun isWellFormedUnicode(value: String): Boolean {
            var index = 0
            while (index < value.length) {
                val char = value[index]
                if (char.isHighSurrogate()) {
                    if (index + 1 >= value.length || !value[index + 1].isLowSurrogate()) return false
                    index += 2
                } else if (char.isLowSurrogate()) {
                    return false
                } else {
                    index++
                }
            }
            return true
        }
    }
}
