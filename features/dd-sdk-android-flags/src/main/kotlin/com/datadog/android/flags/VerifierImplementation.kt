/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

/**
 * The code that verifies the certificate chain and the signature of a signed assignment response.
 *
 * Experimental. This is a proof of concept for response signing, which is in preview on the Datadog staging site. The
 * API can change or be removed in a minor release.
 */
@Suppress("PackageNameVisibility") // Internal until the public signing API (PR D) ships.
internal enum class VerifierImplementation {
    /** The Kotlin verifier with the platform JCA provider. This is the default. */
    NATIVE,

    /**
     * The Rust verify core of libdd-rc, through JNI. The app must also add the optional `dd-sdk-android-flags-rust`
     * module (arm64-v8a and x86_64 only). Without that module, or on another ABI, every signed response fails closed
     * with [ResponseSigningFailureReason.UNAVAILABLE_CRYPTO]. The SDK never falls back to [NATIVE].
     */
    RUST
}
