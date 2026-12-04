/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

/**
 * A property of a view that its wireframes do not reproduce. [expected] is what the view really
 * has; [actual] is what the wireframes say or imply.
 */
internal class PropertyIssue(
    val view: ViewInfo,
    val property: String,
    val expected: String,
    val actual: String
)
