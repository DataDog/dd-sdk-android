/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

internal const val MAX_STALE_AGE_MESSAGE =
    "The flags reached the maximum stale age. Evaluations return the default values until the client receives new flags."

/**
 * Indicates that the served flags reached the age that [FlagsConfiguration.Builder.maxStaleAge] sets.
 *
 * Evaluations return defaults until a new response arrives.
 */
class FlagsMaxStaleAgeException internal constructor() : RuntimeException(MAX_STALE_AGE_MESSAGE)
