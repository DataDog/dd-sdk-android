/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.internal.composition.CaptureGenerationContext
import com.datadog.android.sessionreplay.internal.composition.CaptureTimeProvider
import com.datadog.android.sessionreplay.internal.composition.DefaultCapturedIdentityFactory
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

@RunWith(AndroidJUnit4::class)
internal class CapturedHintRenderingTest {
    @Test
    fun mustPreserveNativeHintPixelsWhenCaptureAndInvoke() {
        for (fakeHint in listOf(SOFT_HINT, "First line\nSecond line\nThird line\nFourth line")) {
            for (gravity in listOf(Gravity.TOP, Gravity.CENTER_VERTICAL, Gravity.BOTTOM)) {
                for (multiplier in listOf(1f, 3f)) {
                    // Given
                    val fixture = Fixture(fakeHint = fakeHint)
                    lateinit var expected: Bitmap
                    lateinit var captured: CapturedViewData
                    fixture.onMain {
                        fixture.view.gravity = Gravity.START or gravity
                        fixture.view.setLineSpacing(if (multiplier == 1f) 40f else 0f, multiplier)
                        fixture.layout()
                        expected = fixture.draw()
                        captured = fixture.mapper.capture(fixture.view, fixture.context)
                        // The deferred render must retain copied configuration and filtered text only.
                        fixture.view.hint = "Changed after capture"
                        fixture.view.maxLines = 8
                        fixture.view.textSize = 50f
                    }

                    // When
                    val result = captured.map(fixture.context) as CapturedViewMapperResult.Wireframes
                    val actual = fixture.render()

                    // Then
                    assertTrue(result.wireframes.single() is CapturedWireframe.Pixel)
                    assertTrue("gravity=$gravity spacingMultiplier=$multiplier", expected.sameAs(actual))
                }
            }
        }
    }

    @Test
    fun mustRenderOnlyFilteredGlyphsWhenCaptureAndInvoke() {
        // Given
        val fixture = Fixture(maskedText = "***** ***** ***** ***** ***** ***** ***** *****")
        lateinit var expected: Bitmap
        lateinit var captured: CapturedViewData
        fixture.onMain {
            fixture.layout()
            val fakePrivateImage = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.RED)
            }
            fixture.view.paint.shader = BitmapShader(fakePrivateImage, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            captured = fixture.mapper.capture(fixture.view, fixture.context)
            fixture.view.paint.shader = null
            fixture.view.hint = fixture.maskedText
            fixture.view.typeface = Typeface.DEFAULT
            fixture.layout()
            expected = fixture.draw()
        }

        // When
        val actual = fixture.render()
        val result = captured.map(fixture.context) as CapturedViewMapperResult.Wireframes

        // Then
        assertTrue(result.wireframes.single() is CapturedWireframe.Pixel)
        assertTrue(expected.sameAs(actual))
        assertTrue(fixture.pending.single().skipsTextDetection)
    }

    @Test
    fun mustReuseUnchangedPixelsWhenCaptureAndInvoke() {
        // Given
        val fixture = Fixture()
        fixture.onMain {
            fixture.layout()
            fixture.mapper.capture(fixture.view, fixture.context)
        }
        val first = fixture.render()
        fixture.pending.clear()

        // When
        fixture.onMain { fixture.mapper.capture(fixture.view, fixture.context) }
        val second = fixture.render()

        // Then
        assertSame(first, second)
    }

    @Test
    fun mustInvalidateChangedPixelsWhenCaptureAndInvoke() {
        // Given
        val fixture = Fixture()
        fixture.onMain {
            fixture.layout()
            fixture.mapper.capture(fixture.view, fixture.context)
        }
        var previous = fixture.render()
        val changes: List<() -> Unit> = listOf(
            { fixture.view.hint = "Another unchanged-length hint with different glyphs" },
            { fixture.view.setHintTextColor(Color.BLUE) },
            { fixture.view.textScaleX = 0.9f },
            { fixture.view.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20.5f) },
            { fixture.view.paint.isUnderlineText = true },
            {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    fixture.view.paint.wordSpacing = 8f
                } else {
                    fixture.view.paint.textSkewX = 0.2f
                }
            },
            { fixture.view.setLineSpacing(50f, 1f) },
            { fixture.view.setPadding(17, 11, 13, 17) },
            { fixture.maskedText = "***** ***** ***** ***** *****" }
        )
        for (change in changes) {
            fixture.pending.clear()
            lateinit var expected: Bitmap
            fixture.onMain {
                change()
                fixture.layout()
                fixture.mapper.capture(fixture.view, fixture.context)
                if (fixture.maskedText != null) {
                    fixture.view.hint = fixture.maskedText
                    fixture.view.typeface = Typeface.DEFAULT
                    fixture.layout()
                }
                expected = fixture.draw()
            }

            // When
            val actual = fixture.render()

            // Then
            assertNotSame(previous, actual)
            assertTrue(expected.sameAs(actual))
            previous = actual
        }
    }

    @Test
    fun mustFreezeLocaleDirectionWhenCaptureAndInvoke() {
        // Given
        val originalLocale = Locale.getDefault()
        val fixture = Fixture()
        try {
            fixture.onMain {
                Locale.setDefault(Locale.ENGLISH)
                fixture.view.textDirection = View.TEXT_DIRECTION_LOCALE
                fixture.layout()
                fixture.mapper.capture(fixture.view, fixture.context)
            }
            val first = fixture.render()
            fixture.pending.clear()

            // When
            lateinit var expected: Bitmap
            fixture.onMain {
                Locale.setDefault(Locale.forLanguageTag("ar"))
                assertEquals(View.LAYOUT_DIRECTION_RTL, TextUtils.getLayoutDirectionFromLocale(Locale.getDefault()))
                fixture.view.textDirection = View.TEXT_DIRECTION_LTR
                fixture.view.textDirection = View.TEXT_DIRECTION_LOCALE
                fixture.layout()
                assertEquals(View.TEXT_DIRECTION_LOCALE, fixture.view.textDirection)
                fixture.mapper.capture(fixture.view, fixture.context)
                expected = fixture.draw()
            }
            fixture.onMain { Locale.setDefault(Locale.ENGLISH) }
            val second = fixture.render()

            // Then
            assertNotSame(first, second)
            assertTrue(expected.sameAs(second))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun mustInvalidateNativeVariationOverridesWhenCaptureAndInvoke() {
        // Given
        // This public API arrived after compileSdk 36; native measurement equality must cover it.
        assumeTrue(Build.VERSION.SDK_INT >= 37)
        val fontPath = "/system/fonts/RobotoFlex-Regular.ttf"
        assumeTrue(File(fontPath).exists())
        val setter = Paint::class.java.getMethod("setFontVariationOverride", String::class.java)
        val fixture = Fixture()
        lateinit var original: Bitmap
        fixture.onMain {
            fixture.view.typeface = Typeface.createFromFile(fontPath)
            setter.invoke(fixture.view.paint, "'wght' 100")
            fixture.layout()
            fixture.mapper.capture(fixture.view, fixture.context)
            original = fixture.draw()
        }
        val first = fixture.render()
        assertTrue(original.sameAs(first))
        fixture.pending.clear()

        // When
        lateinit var expected: Bitmap
        fixture.onMain {
            setter.invoke(fixture.view.paint, "'wght' 900")
            val fakeHint = fixture.view.hint
            fixture.view.hint = fakeHint.toString() + " "
            fixture.view.hint = fakeHint
            fixture.layout()
            fixture.mapper.capture(fixture.view, fixture.context)
            expected = fixture.draw()
        }
        val second = fixture.render()

        // Then
        assertTrue(!original.sameAs(expected))
        assertNotSame(first, second)
        assertTrue(expected.sameAs(second))
    }

    private class Fixture(var maskedText: String? = null, fakeHint: String = SOFT_HINT) {
        private val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var view: TextView
        val pending = mutableListOf<PendingPixelCapture>()
        val mapper = object : CapturedTextViewMapper<TextView>(
            backgroundShapeStyleResolver = CapturedBackgroundShapeStyleResolver(InternalLogger.UNBOUND),
            internalLogger = InternalLogger.UNBOUND
        ) {
            override fun resolveCapturedText(
                view: TextView,
                textAndInputPrivacy: TextAndInputPrivacy,
                isOption: Boolean
            ): CapturedText = CapturedText(maskedText ?: view.hint.toString(), isMasked = maskedText != null)
        }
        private val identities = DefaultCapturedIdentityFactory(RumViewIdentityScope("native-hint"))
        val context = CapturedMappingContext(
            identityFactory = identities,
            ownerIdentity = identities.view(identities.window("window"), "hint"),
            screenDensity = 1f,
            bounds = CapturedBounds(0, 0, WIDTH.toLong(), HEIGHT.toLong()),
            imagePrivacy = ImagePrivacy.MASK_ALL,
            pendingPixelCaptureSink = PendingPixelCaptureSink { pending += it }
        )

        init {
            onMain {
                val fakeContext = object : ContextWrapper(instrumentation.targetContext) {
                    override fun getApplicationInfo(): ApplicationInfo =
                        ApplicationInfo(baseContext.applicationInfo).apply {
                            flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
                        }
                }
                view = TextView(fakeContext).apply {
                    layoutParams = ViewGroup.LayoutParams(WIDTH, HEIGHT)
                    hint = fakeHint
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, 20f)
                    typeface = Typeface.MONOSPACE
                    textScaleX = 0.65f
                    setHintTextColor(Color.BLACK)
                    setPadding(7, 11, 13, 17)
                    includeFontPadding = false
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.TOP or Gravity.START
                    setLineSpacing(40f, 1f)
                }
            }
        }

        fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

        fun layout() {
            view.measure(
                View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
            )
            view.layout(0, 0, WIDTH, HEIGHT)
        }

        fun draw(): Bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).also {
            view.draw(Canvas(it))
        }

        fun render(): Bitmap {
            assertEquals(1, pending.size)
            val generation = CaptureGenerationContext(1L, 0L, Long.MAX_VALUE / 2, CaptureTimeProvider { 0L })
            val token = checkNotNull(generation.createWorkToken())
            val bitmap = pending.single().renderBitmap?.invoke(token)
            assertNotNull(bitmap)
            token.complete()
            return checkNotNull(bitmap)
        }
    }

    private companion object {
        const val SOFT_HINT = "Alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron"
        const val WIDTH = 240
        const val HEIGHT = 280
    }
}
