/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Size
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.mock

internal class ComposeVectorPainterRasterizerTest {
    private val stubSource: Bitmap = mock {
        on { width }.thenReturn(48)
        on { height }.thenReturn(32)
    }

    @Test
    fun `M use the application's last draw size W drawSize { fractional draw }`() {
        // Given: Compose packs a Size as the raw bits of its width and height.
        val packed = (30.5f.toRawBits().toLong() shl Int.SIZE_BITS) or (20.25f.toRawBits().toLong() and 0xFFFFFFFFL)

        // When
        val result = ComposeVectorPainterRasterizer.drawSize(packed, stubSource)

        // Then: drawing at any other size would re-render the app's shared vector cache.
        assertThat(result).isEqualTo(Size(30.5f, 20.25f))
    }

    @ParameterizedTest
    @ValueSource(strings = ["missing", "unspecified", "empty"])
    fun `M use the cached image size W drawSize { no usable draw size }`(fakeDrawSize: String) {
        // Given
        val packed = when (fakeDrawSize) {
            "unspecified" -> (Float.NaN.toRawBits().toLong() shl Int.SIZE_BITS) or
                (Float.NaN.toRawBits().toLong() and 0xFFFFFFFFL)
            "empty" -> 0L
            else -> null
        }

        // When
        val result = ComposeVectorPainterRasterizer.drawSize(packed, stubSource)

        // Then
        assertThat(result).isEqualTo(Size(48f, 32f))
    }
}
