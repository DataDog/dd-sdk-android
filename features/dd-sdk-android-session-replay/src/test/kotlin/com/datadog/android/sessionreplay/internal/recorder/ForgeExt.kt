/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import fr.xgouchet.elmyr.Forge
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

internal fun Forge.aMockViewWithChildren(
    numberOfChildren: Int,
    currentLevel: Int,
    maxLevel: Int = 10
): View {
    if (currentLevel >= maxLevel) {
        return aMockView()
    }
    val level = currentLevel + 1
    val mockViewGroup: ViewGroup = aMockView()
    whenever(mockViewGroup.childCount).thenReturn(numberOfChildren)
    for (i in 0 until numberOfChildren) {
        val mockChildGroup = aMockViewWithChildren(
            numberOfChildren,
            level,
            maxLevel
        )
        whenever(mockViewGroup.getChildAt(i)).thenReturn(mockChildGroup)
    }
    return mockViewGroup
}

internal inline fun <reified T : View> Forge.aMockView(): T {
    return mock {
        val absX = anInt(min = 0)
        val absY = anInt(min = 0)
        whenever(it.getLocationOnScreen(any())).thenAnswer { invocation ->
            val location = (
                invocation.arguments[0]
                    as IntArray
                )
            location[0] = absX
            location[1] = absY
            null
        }
        whenever(it.x).thenReturn(aFloat(min = 0f))
        whenever(it.y).thenReturn(aFloat(min = 0f))
        whenever(it.width).thenReturn(anInt(min = 1))
        whenever(it.height).thenReturn(anInt(min = 1))
        whenever(it.isShown).thenReturn(true)
        whenever(it.alpha).thenReturn(1f)
    }
}

// App resource ids have the 0x7F package byte; generated ids (no package byte) never resolve.
internal fun Forge.anAppResourceId(): Int = anInt(min = 0x7F000000, max = Int.MAX_VALUE)

// Ids returned by View.generateViewId() are in [1, 0x00FFFFFF].
internal fun Forge.aGeneratedViewId(): Int = anInt(min = 1, max = 0x01000000)

internal fun Forge.aMockTextView(): TextView {
    return aMockView<TextView>().apply {
        whenever(currentTextColor).thenReturn(anInt(min = 0, max = 0xffffff))
        whenever(textSize).thenReturn(aPositiveFloat(true))
    }
}
