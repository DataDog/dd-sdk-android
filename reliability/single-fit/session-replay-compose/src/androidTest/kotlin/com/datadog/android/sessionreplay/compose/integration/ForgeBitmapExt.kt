/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.integration

import android.graphics.Bitmap
import fr.xgouchet.elmyr.Forge

internal fun Forge.aSolidBitmap(
    color: Int,
    width: Int = anInt(min = 16, max = 64),
    height: Int = anInt(min = 16, max = 64)
): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
