/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.integration.tests.utils

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.ResponseSigningMode

/**
 * Opts into response signing with test-only anchors. The public API pins the staging root only, and test
 * credentials cannot chain to it, so this sets the internal test override through reflection. [buildFloor] is 0 by
 * default, because the shared fixtures run at times before the release build floor. [version] is the
 * `ResponseSigningVersion` name; these tests sign v1 transcripts, so it is `V1` by default.
 */
internal fun FlagsConfiguration.Builder.responseSigningWithTestRoots(
    mode: ResponseSigningMode,
    roots: List<String>,
    expireVerifiedFlags: Boolean = false,
    buildFloor: Long = 0L,
    version: String = "V1",
    maxStaleAgeMs: Long = DEFAULT_MAX_STALE_AGE_MS
): FlagsConfiguration.Builder {
    experimentalResponseSigning(mode)
    val versionClass = Class.forName("com.datadog.android.flags.internal.signing.ResponseSigningVersion")
    val versionValue = versionClass.enumConstants.first { (it as Enum<*>).name == version }
    val configuration = Class.forName("com.datadog.android.flags.internal.signing.ResponseSigningConfiguration")
        .getDeclaredConstructor(
            ResponseSigningMode::class.java,
            List::class.java,
            Boolean::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            versionClass,
            Long::class.javaPrimitiveType
        )
        .newInstance(mode, roots.toList(), expireVerifiedFlags, buildFloor, versionValue, maxStaleAgeMs)
    FlagsConfiguration.Builder::class.java.getDeclaredField("responseSigning").apply {
        isAccessible = true
        set(this@responseSigningWithTestRoots, configuration)
    }
    return this
}

/** The SDK default maximum stale age: 8 hours. */
internal const val DEFAULT_MAX_STALE_AGE_MS = 8L * 60 * 60 * 1000
