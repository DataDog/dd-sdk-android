/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration.tests.utils

import com.datadog.android.flags.FlagsConfiguration
import java.util.Locale

/** The response signing modes. They have the names of the internal `ResponseSigningMode` values. */
internal enum class SigningMode { OFF, OBSERVE, REQUIRED }

/** The verifier implementations. They have the names of the internal `VerifierImplementation` values. */
internal enum class SigningVerifier { NATIVE, RUST }

/** The signing failure reasons. They have the names of the internal `ResponseSigningFailureReason` values. */
internal enum class SigningFailure {
    UNSUPPORTED_REQUEST,
    UNAVAILABLE_CRYPTO,
    MISSING_ANCHOR,
    MISSING_PROOF,
    INVALID_PROOF,
    RESPONSE_TOO_LARGE,
    INVALID_CERTIFICATE,
    INVALID_SIGNATURE,
    EXPIRED_PROOF,
    UNSUPPORTED_SITE,
    REVOKED_CERTIFICATE;

    /** The cross-SDK reason code. */
    val code: String get() = name.lowercase(Locale.US).replace('_', '-')
}

/** The internal error of a signing failure. */
internal val SIGNING_EXCEPTION: Class<*> = Class.forName("com.datadog.android.flags.FlagsResponseSigningException")

/** The internal error of the maximum stale age. */
internal val MAX_STALE_AGE_EXCEPTION: Class<*> = Class.forName("com.datadog.android.flags.FlagsMaxStaleAgeException")

/** The reason of a signing failure, or null if this is not a signing failure. */
internal fun Throwable?.signingFailure(): SigningFailure? {
    if (this == null || !SIGNING_EXCEPTION.isInstance(this)) return null
    val reason = SIGNING_EXCEPTION.getMethod("getReason").invoke(this) as Enum<*>
    return SigningFailure.valueOf(reason.name)
}

/**
 * Turns response signing on through the internal builder state. Signing has no public option yet, so this sets the
 * internal fields through reflection. [roots] empty uses the pinned anchor. [buildFloor] null keeps the release build
 * floor.
 */
internal fun FlagsConfiguration.Builder.responseSigningForTest(
    mode: SigningMode,
    roots: List<String> = emptyList(),
    expireVerifiedFlags: Boolean = false,
    buildFloor: Long? = null,
    verifier: SigningVerifier = SigningVerifier.NATIVE
): FlagsConfiguration.Builder {
    val modeClass = Class.forName("com.datadog.android.flags.ResponseSigningMode")
    val internalMode = checkNotNull(modeClass.enumConstants).single { (it as Enum<*>).name == mode.name }
    val verifierClass = Class.forName("com.datadog.android.flags.VerifierImplementation")
    val internalVerifier = checkNotNull(verifierClass.enumConstants).single { (it as Enum<*>).name == verifier.name }
    val configurationClass = Class.forName("com.datadog.android.flags.internal.signing.ResponseSigningConfiguration")
    val floor = buildFloor ?: Class.forName("com.datadog.android.flags.internal.signing.ResponseSigningVerifier")
        .getDeclaredField("BUILD_FLOOR").apply { isAccessible = true }.getLong(null)
    val configuration = configurationClass
        .getDeclaredConstructor(
            modeClass,
            List::class.java,
            Boolean::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            verifierClass
        )
        .newInstance(internalMode, roots.toList(), expireVerifiedFlags, floor, internalVerifier)
    val factory = Class.forName("com.datadog.android.flags.internal.signing.ResponseSigningComponents")
        .getDeclaredField("INSTANCE").get(null)
    setField("responseSigning", configuration)
    setField("responseSigningFactory", factory)
    return this
}

/**
 * Opts into response signing with test-only anchors. Test credentials cannot chain to the pinned staging root, so this
 * sets the internal test roots. [buildFloor] is 0 by default, because the shared fixtures run at times before the
 * release build floor.
 */
internal fun FlagsConfiguration.Builder.responseSigningWithTestRoots(
    mode: SigningMode,
    roots: List<String>,
    expireVerifiedFlags: Boolean = false,
    buildFloor: Long = 0L,
    verifier: SigningVerifier = SigningVerifier.NATIVE
): FlagsConfiguration.Builder = responseSigningForTest(mode, roots, expireVerifiedFlags, buildFloor, verifier)

/** Sets the internal maximum stale age of served flags. */
internal fun FlagsConfiguration.Builder.maxStaleAgeForTest(maxStaleAgeMs: Long): FlagsConfiguration.Builder {
    setField("maxStaleAgeMs", maxStaleAgeMs)
    return this
}

private fun FlagsConfiguration.Builder.setField(name: String, value: Any?) {
    FlagsConfiguration.Builder::class.java.getDeclaredField(name).apply {
        isAccessible = true
        set(this@setField, value)
    }
}
