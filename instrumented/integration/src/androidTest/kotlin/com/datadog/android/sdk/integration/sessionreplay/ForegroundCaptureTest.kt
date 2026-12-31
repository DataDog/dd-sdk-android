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
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.internal.composition.DefaultViewForegroundRasterizer
import com.datadog.android.sessionreplay.internal.composition.ViewOutlineClip
import com.google.android.material.R
import com.google.android.material.internal.ForegroundLinearLayout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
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

    @Test
    fun roundedOutlineClipsForegroundRaster() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            // Given
            val stubView = View(instrumentation.targetContext)
            stubView.foreground = ColorDrawable(Color.RED)
            stubView.layout(0, 0, WIDTH_PX, HEIGHT_PX)
            val provider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, HEIGHT_PX / 2f)
                }
            }
            stubView.outlineProvider = provider
            stubView.clipToOutline = true
            val clip = (
                ViewOutlineClip.read(
                    stubView,
                    provider,
                    BuildSdkVersionProvider.DEFAULT
                ) as ViewOutlineClip.Result.Clip
                ).clip
            val testedRasterizer = DefaultViewForegroundRasterizer(InternalLogger.UNBOUND)

            // When
            val bitmap = testedRasterizer.rasterize(stubView, clip)

            // Then
            checkNotNull(bitmap)
            try {
                assertEquals(Color.TRANSPARENT, bitmap.getPixel(0, 0))
                assertEquals(Color.RED, bitmap.getPixel(WIDTH_PX / 2, HEIGHT_PX / 2))
            } finally {
                bitmap.recycle()
            }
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
