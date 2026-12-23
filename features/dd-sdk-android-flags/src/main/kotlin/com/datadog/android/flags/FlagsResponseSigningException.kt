/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

/**
 * Experimental. A flag fetch failed because response signing rejected it, not because of the network.
 *
 * @property reason why verification failed; [ResponseSigningFailureReason.code] is the cross-SDK code.
 */
@Suppress("PackageNameVisibility") // Internal until the public response signing API ships.
internal class FlagsResponseSigningException(
    val reason: ResponseSigningFailureReason
) : RuntimeException(reason.message)
