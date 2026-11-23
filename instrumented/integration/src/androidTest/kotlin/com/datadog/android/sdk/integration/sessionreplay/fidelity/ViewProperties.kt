/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.Rect

/**
 * What a view really looks like, read from the view itself. All rectangles are in screen pixels.
 * [backgroundInk] is the part of [frame] the view's background actually paints on.
 */
internal class ViewProperties(
    val frame: Rect,
    val isTransformed: Boolean,
    val text: TextProperties?,
    val backgroundInk: Rect?
)
