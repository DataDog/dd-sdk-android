/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.RectF

/**
 * What a `TextView` really shows, which is its hint when it is empty. [block] is the laid-out text
 * in screen pixels (the widest line and the whole height); it is null when it is not meaningful,
 * such as for nothing shown or right to left layouts.
 */
internal class TextProperties(
    val text: String,
    val color: Int,
    val sizePx: Float,
    val block: RectF?
)
