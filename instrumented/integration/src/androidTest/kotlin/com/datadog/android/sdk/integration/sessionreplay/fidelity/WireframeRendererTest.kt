/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.Color
import android.graphics.Rect
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

internal class WireframeRendererTest {

    @Test
    fun drawsLeftToRightTextAtTheEdgeTheWireframeNames() {
        // When
        val atLeft = inkOf(ENGLISH, horizontal = "left")
        val atRight = inkOf(ENGLISH, horizontal = "right")

        // Then
        assertThat(atLeft.right).isLessThan(WIDTH / 2)
        assertThat(atRight.left).isGreaterThan(WIDTH / 2)
    }

    // region Internal

    private fun inkOf(text: String, horizontal: String): Rect {
        val wireframe = JsonParser.parseString(
            """{"id":1,"type":"text","x":0,"y":0,"width":$WIDTH,"height":$HEIGHT,"text":${JsonPrimitive(text)},""" +
                """"textStyle":{"color":"#000000ff","size":18,"family":"roboto, sans-serif"},""" +
                """"textPosition":{"padding":{"top":0,"bottom":0,"left":0,"right":0},""" +
                """"alignment":{"horizontal":"$horizontal","vertical":"top"}}}"""
        ).asJsonObject
        val bitmap = WireframeRenderer(density = 1f).render(listOf(wireframe), WIDTH, HEIGHT).bitmap
        var left = Int.MAX_VALUE
        var right = -1
        for (x in 0 until WIDTH) {
            for (y in 0 until HEIGHT) {
                if (bitmap.getPixel(x, y) != Color.WHITE) {
                    left = minOf(left, x)
                    right = maxOf(right, x)
                }
            }
        }
        bitmap.recycle()
        return Rect(left, 0, right, HEIGHT)
    }

    // endregion

    private companion object {
        const val WIDTH = 300
        const val HEIGHT = 40
        const val ENGLISH = "Hello world"
    }
}
