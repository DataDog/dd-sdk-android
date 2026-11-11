/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.BulletSpan
import android.text.style.CharacterStyle
import android.text.style.DrawableMarginSpan
import android.text.style.ForegroundColorSpan
import android.text.style.IconMarginSpan
import android.text.style.ImageSpan
import android.text.style.ParagraphStyle
import android.widget.TextView
import com.datadog.android.api.InternalLogger
import com.datadog.android.utils.verifyLog
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

internal class TextViewTextRasterizerTest {
    private val mockLayout: Layout = mock()
    private val mockBitmap: Bitmap = mock()
    private val mockInternalLogger: InternalLogger = mock()
    private val testedRasterizer = DefaultTextViewTextRasterizer(mockInternalLogger)

    @ParameterizedTest
    @ValueSource(strings = ["replacement", "icon", "drawable", "application"])
    fun `M not allocate pixels W rasterize { span can draw images }`(fakeSpan: String) {
        // Given
        val characterSpans: Array<CharacterStyle> = when (fakeSpan) {
            "replacement" -> arrayOf(mock<ImageSpan>())
            "application" -> arrayOf(ApplicationShaderSpan())
            else -> emptyArray()
        }
        val paragraphSpans: Array<ParagraphStyle> = when (fakeSpan) {
            "icon" -> arrayOf(mock<IconMarginSpan>())
            "drawable" -> arrayOf(mock<DrawableMarginSpan>())
            else -> emptyArray()
        }
        val stubView = textView(spanned(characterSpans, paragraphSpans))

        // When
        val result = mockStatic(Bitmap::class.java).use { factory ->
            testedRasterizer.rasterize(stubView).also {
                factory.verifyNoInteractions()
            }
        }

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M draw glyph pixels W rasterize { framework text styling only }`() {
        // Given
        val stubView = textView(spanned(arrayOf(mock<ForegroundColorSpan>()), arrayOf(mock<BulletSpan>())))

        // When
        val result = rasterize(stubView)

        // Then
        assertThat(result).isSameAs(mockBitmap)
        verify(mockLayout).draw(any())
    }

    @Test
    fun `M recycle pixels and log W rasterize { application span throws }`() {
        // Given
        val stubView = textView("visible text")
        val fakeFailure = IllegalStateException("span")
        doThrow(fakeFailure).whenever(mockLayout).draw(any())

        // When
        val result = rasterize(stubView)

        // Then
        assertThat(result).isNull()
        verify(mockBitmap).recycle()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            "Failed to rasterize TextView text",
            throwable = fakeFailure,
            onlyOnce = true
        )
    }

    @Test
    fun `M recycle pixels and propagate W rasterize { application span throws an Error }`() {
        // Given
        val stubView = textView("visible text")
        val fakeError = StackOverflowError("span")
        doThrow(fakeError).whenever(mockLayout).draw(any())

        // When + Then
        assertThatThrownBy { rasterize(stubView) }.isSameAs(fakeError)
        verify(mockBitmap).recycle()
    }

    private fun rasterize(view: TextView): Bitmap? = mockStatic(Bitmap::class.java).use { factory ->
        factory.`when`<Bitmap> { Bitmap.createBitmap(100, 40, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
        mockConstruction(Canvas::class.java).use { testedRasterizer.rasterize(view) }
    }

    private fun textView(text: CharSequence): TextView {
        val stubView: TextView = mock()
        whenever(stubView.layout).thenReturn(mockLayout)
        whenever(stubView.width).thenReturn(100)
        whenever(stubView.height).thenReturn(40)
        whenever(mockLayout.text).thenReturn(text)
        return stubView
    }

    private fun spanned(characterSpans: Array<CharacterStyle>, paragraphSpans: Array<ParagraphStyle>): Spanned {
        val stubText: Spanned = mock()
        whenever(stubText.length).thenReturn(12)
        whenever(stubText.getSpans(0, 12, CharacterStyle::class.java)).thenReturn(characterSpans)
        whenever(stubText.getSpans(0, 12, ParagraphStyle::class.java)).thenReturn(paragraphSpans)
        return stubText
    }

    /** An application span can paint an image through its shader without being a ReplacementSpan. */
    private class ApplicationShaderSpan : CharacterStyle() {
        override fun updateDrawState(tp: TextPaint) = Unit
    }
}
