/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

/**
 * Marker for the experimental Flags API.
 */
@RequiresOptIn(
    message = "This is an experimental Flags API. Response signing is experimental and works only with the default" +
        " flags endpoint of a Datadog site. It can change or be removed in a minor release.",
    level = RequiresOptIn.Level.WARNING
)
@Retention(AnnotationRetention.BINARY)
annotation class ExperimentalFlagsApi
