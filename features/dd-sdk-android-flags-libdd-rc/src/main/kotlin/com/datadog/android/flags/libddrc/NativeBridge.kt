/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.libddrc

/** JNI entry points in `rust/src/lib.rs`. Keep the signatures in sync. */
internal object NativeBridge {
    init {
        System.loadLibrary("ddrcverify")
    }

    /** Returns a native handle. Throws [IllegalArgumentException] on bad input. */
    @JvmStatic
    external fun nativeCreate(roots: Array<ByteArray>, endpointHostname: String): Long

    /** Returns the number of certificates that did not parse. */
    @JvmStatic
    external fun nativeAddCertificates(handle: Long, certs: Array<ByteArray>): Int

    /** Returns `null` when accepted, else `"<kind>\n<message>"`. */
    @JvmStatic
    external fun nativeVerify(handle: Long, payload: ByteArray, detachedSignature: ByteArray): String?

    @JvmStatic
    external fun nativeDestroy(handle: Long)
}
