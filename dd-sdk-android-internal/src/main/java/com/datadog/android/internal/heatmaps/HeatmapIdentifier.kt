/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.heatmaps

import com.datadog.android.internal.utils.toHexString
import java.io.UnsupportedEncodingException
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException

/**
 * A stable, globally unique identifier for a UI element, used to correlate
 * RUM tap actions with Session Replay wireframes for heatmap rendering.
 *
 * @property rawValue the hex-encoded SHA-256 hash string that uniquely identifies the element.
 */
data class HeatmapIdentifier(val rawValue: String) {

    companion object {

        private const val SEPARATOR = "/"

        private const val SCREEN_NAMESPACE_VIEW_PREFIX = "view:"

        /**
         * Creates a [HeatmapIdentifier] for the given UI element by hashing its canonical path,
         * or null if hashing fails.
         *
         * All string parameters must be **raw, unencoded** values — this function applies
         * percent-encoding internally. Cross-platform SDKs must pass raw strings (e.g. the
         * literal screen name returned by `getCurrentViewUrl()`, not a pre-encoded version)
         * so that the identifier is always produced by the same Android encoding logic.
         *
         * @param elementPath the path segments from the root view down to this element,
         *   where each segment identifies a view in the hierarchy (e.g. its resource entry name).
         * @param screenName the current RUM view URL, used to scope identifiers to a screen.
         *   The `view:` namespace prefix is applied internally — callers pass the raw URL
         *   (e.g. `https://example.com/home`), not the prefixed form.
         * @param appPackageName the application package name (e.g. `com.example.app`),
         *   used to globally namespace identifiers across apps.
         * @param onHashingFailure invoked with the caught exception if hashing fails.
         */
        fun create(
            elementPath: List<String>,
            screenName: String,
            appPackageName: String,
            onHashingFailure: (Throwable) -> Unit = {}
        ): HeatmapIdentifier? {
            return try {
                val path = canonicalPath(elementPath, screenName, appPackageName)
                HeatmapIdentifier(sha256Hex(path))
            } catch (e: NoSuchAlgorithmException) {
                // Unreachable on Android: SHA-256 is always available.
                onHashingFailure(e)
                null
            } catch (e: UnsupportedEncodingException) {
                // Thrown by URLEncoder.encode if UTF-8 is unavailable (unreachable on Android).
                onHashingFailure(e)
                null
            }
        }

        private fun canonicalPath(
            elementPath: List<String>,
            screenName: String,
            appPackageName: String
        ): String = buildString {
            append(escape(appPackageName))
            append(SEPARATOR)
            append(escape(SCREEN_NAMESPACE_VIEW_PREFIX + screenName))
            for (segment in elementPath) {
                append(SEPARATOR)
                append(escape(segment))
            }
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // UnsupportedEncodingException caught in create()
        private fun escape(input: String): String = URLEncoder.encode(input, "UTF-8")

        // MessageDigest.getInstance() does a provider lookup on every call. MessageDigest isn't
        // thread-safe and identifiers are created on several threads, so keep one per thread.
        // digest(ByteArray) resets the instance, so no state carries over between calls.
        private val sha256Digest = object : ThreadLocal<MessageDigest>() {
            @Suppress("UnsafeThirdPartyFunctionCall") // NoSuchAlgorithmException caught in create()
            override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-256")
        }

        private fun sha256Hex(input: String): String {
            // ThreadLocal.get() is annotated nullable, but never returns null: initialValue() is non-null.
            @Suppress("TYPE_MISMATCH_BASED_ON_JAVA_ANNOTATIONS")
            val digest: MessageDigest = sha256Digest.get()
            // digest(ByteArray): input is non-null, DigestException not thrown on this overload.
            @Suppress("UnsafeThirdPartyFunctionCall")
            return digest.digest(input.toByteArray(Charsets.UTF_8)).toHexString()
        }
    }
}
