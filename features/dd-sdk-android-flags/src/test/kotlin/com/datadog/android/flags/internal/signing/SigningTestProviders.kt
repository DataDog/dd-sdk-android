/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import java.security.Provider
import java.security.Security

/** The desktop JVM provider with P-256 ECDSA; the unit tests pass it to the verifier instead of `AndroidOpenSSL`. */
internal val TEST_PROVIDER: Provider = checkNotNull(Security.getProvider("SunEC")) { "SunEC is not available" }

/** A test root with its anchor, or an empty anchor if the root is not a certificate of the profile. */
internal fun testRoot(certificate: String): PinnedRoot =
    PinnedRoot(certificate, ResponseSigningTrustRoots.anchor(certificate).orEmpty())
