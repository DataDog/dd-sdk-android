/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.datadog.android.sdk.integration.sessionreplay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.internal.composition.DefaultViewForegroundRasterizer
import com.google.android.material.R
import com.google.android.material.internal.ForegroundLinearLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
internal class ForegroundCaptureTest {

    @Test
    fun forwardingGetterPreservesForegroundOpacity() {
        // Given
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val stubView = ForwardingForegroundView(instrumentation.targetContext)
            assertForegroundMatchesDrawing(stubView)
        }
    }

    @Test
    @SuppressLint("RestrictedApi") // Exercise Material's separately stored foreground with its real implementation.
    fun materialForegroundMatchesViewDrawing() {
        // Given
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_MaterialComponents)
            val stubView = ForegroundLinearLayout(context)
            assertForegroundMatchesDrawing(stubView)
        }
    }

    @Test
    fun transparentDrawableRetainsCustomForegroundPainting() {
        // Given
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val stubView = ForegroundPaintingView(instrumentation.targetContext)
            assertForegroundMatchesDrawing(stubView, ColorDrawable(Color.TRANSPARENT))
        }
    }

    private fun assertForegroundMatchesDrawing(
        stubView: View,
        foreground: Drawable = GradientDrawable().apply { setColor(0x80112233.toInt()) }
    ) {
        stubView.foreground = foreground
        stubView.layout(0, 0, WIDTH_PX, HEIGHT_PX)
        val expected = Bitmap.createBitmap(WIDTH_PX, HEIGHT_PX, Bitmap.Config.ARGB_8888)
        val testedRasterizer = DefaultViewForegroundRasterizer(InternalLogger.UNBOUND)
        try {
            stubView.draw(Canvas(expected))

            // When
            val actual = testedRasterizer.rasterize(stubView)

            // Then
            checkNotNull(actual) { "The visible foreground must be captured" }
            try {
                assertEquals(
                    expected.getPixel(WIDTH_PX / 2, HEIGHT_PX / 2),
                    actual.getPixel(WIDTH_PX / 2, HEIGHT_PX / 2)
                )
            } finally {
                actual.recycle()
            }
        } finally {
            expected.recycle()
        }
    }

    private class ForwardingForegroundView(context: Context) : FrameLayout(context) {
        override fun getForeground(): Drawable? = super.getForeground()
    }

    private class ForegroundPaintingView(context: Context) : FrameLayout(context) {
        private val paint = Paint().apply { color = Color.BLUE }

        override fun onDrawForeground(canvas: Canvas) {
            super.onDrawForeground(canvas)
            canvas.drawRect(20f, 20f, 80f, 60f, paint)
        }
    }

    private companion object {
        const val WIDTH_PX = 100
        const val HEIGHT_PX = 80
    }
}
