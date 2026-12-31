/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.repository

import com.datadog.android.api.context.DatadogContext
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.Locale

/**
 * Identifies the backend configuration that fetched the flags: the flags endpoint, the client token and the env.
 * The value is a SHA-256 digest, so the local cache does not hold the client token.
 */
internal object BackendScope {

    fun of(datadogContext: DatadogContext, customFlagEndpoint: String?): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        val parts =
            listOf(customFlagEndpoint ?: datadogContext.site.name, datadogContext.clientToken, datadogContext.env)
        digest.update(parts.joinToString(SEPARATOR).toByteArray(Charsets.UTF_8))
        digest.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
    } catch (_: NoSuchAlgorithmException) {
        // SHA-256 is required by Android. Without it, no scope matches and stored flags never replace a request.
        null
    }

    private const val SEPARATOR = "\u0000"
}
