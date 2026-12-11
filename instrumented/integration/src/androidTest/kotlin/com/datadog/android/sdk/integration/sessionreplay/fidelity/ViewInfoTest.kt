/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.widget.AutoCompleteTextView
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

/**
 * Checks what is read from real views, which are laid out by hand and painted on a bitmap, so that the
 * place read for a text can be compared with the place where the view paints it.
 */
internal class ViewInfoTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun readsTheHintOfAnEmptyField() {
        // When
        val properties = readTextOf { field(hint = HINT) }

        // Then
        assertThat(properties.text).isEqualTo(HINT)
        assertThat(properties.color).isEqualTo(Color.BLUE)
        assertThat(properties.block).isNotNull()
    }

    @Test
    fun readsTheTextOfAFieldThatHoldsOne() {
        // When
        val (properties, ink) = readTextAndInkOf { field(hint = HINT, text = TYPED) }

        // Then
        assertThat(properties.text).isEqualTo(TYPED)
        assertThat(properties.color).isEqualTo(Color.BLACK)
        assertEnclosesTightly(checkNotNull(properties.block), ink, properties.sizePx)
    }

    @Test
    fun readsNothingOfAnEmptyFieldWithoutHint() {
        // When
        val properties = readTextOf { field(hint = null) }

        // Then
        assertThat(properties.text).isEmpty()
        assertThat(properties.block).isNull()
    }

    @Test
    fun placesAHintAtTheTopOfTheField() {
        // When
        val (properties, ink) = readTextAndInkOf { field(hint = HINT) }

        // Then
        assertEnclosesTightly(checkNotNull(properties.block), ink, properties.sizePx)
    }

    @Test
    fun placesAHintThatWrapsInTheMiddleOfTheField() {
        // When
        val (properties, ink) = readTextAndInkOf {
            field(hint = LONG_HINT, gravity = Gravity.CENTER_VERTICAL or Gravity.START, heightPx = TALL_FIELD_PX)
        }

        // Then
        assertEnclosesTightly(checkNotNull(properties.block), ink, properties.sizePx)
    }

    @Test
    fun placesAHintAtTheBottomCentreOfTheField() {
        // When
        val (properties, ink) = readTextAndInkOf {
            field(hint = HINT, gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, heightPx = TALL_FIELD_PX)
        }

        // Then
        assertEnclosesTightly(checkNotNull(properties.block), ink, properties.sizePx)
    }

    @Test
    fun readsTheHintColorOfTheCurrentState() {
        // Given
        val hintColors = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.GRAY, Color.BLUE)
        )

        // When
        val properties = readTextOf { field(hint = HINT, hintColors = hintColors).apply { isEnabled = false } }

        // Then
        assertThat(properties.color).isEqualTo(Color.GRAY)
    }

    @Test
    fun readsNoHintForAFieldInATextInputLayout() {
        // Given
        val edit = onMainThread {
            val themed = ContextThemeWrapper(context, com.google.android.material.R.style.Theme_MaterialComponents)
            val layout = TextInputLayout(themed)
            layout.hint = HINT
            val edit = TextInputEditText(layout.context)
            layout.addView(edit)
            layout.layOut()
            edit
        }

        // When
        val properties = onMainThread { edit.readTextProperties(Rect(0, 0, edit.width, edit.height)) }

        // Then
        assertThat(edit.hint).isEqualTo(HINT)
        assertThat(properties.text).isEmpty()
        assertThat(properties.block).isNull()
    }

    // region Internal

    private fun field(
        hint: String?,
        text: String = "",
        gravity: Int = Gravity.TOP or Gravity.START,
        heightPx: Int = FIELD_HEIGHT_PX,
        hintColors: ColorStateList = ColorStateList.valueOf(Color.BLUE)
    ): AutoCompleteTextView {
        val field = AutoCompleteTextView(context)
        field.background = null
        field.textSize = TEXT_SIZE_SP
        field.setTextColor(Color.BLACK)
        field.setHintTextColor(hintColors)
        field.gravity = gravity
        field.hint = hint
        field.setText(text)
        field.layOut(widthPx = FIELD_WIDTH_PX, heightPx = heightPx)
        return field
    }

    private fun View.layOut(widthPx: Int = FIELD_WIDTH_PX, heightPx: Int = FIELD_HEIGHT_PX) {
        measure(
            MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY)
        )
        layout(0, 0, widthPx, heightPx)
    }

    private fun readTextOf(create: () -> AutoCompleteTextView): TextProperties {
        return onMainThread {
            val view = create()
            view.readTextProperties(Rect(0, 0, view.width, view.height))
        }
    }

    private fun readTextAndInkOf(create: () -> AutoCompleteTextView): Pair<TextProperties, Rect> {
        return onMainThread {
            val view = create()
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val ink = checkNotNull(inkBoundsOf(bitmap)) { "The view painted nothing" }
            view.readTextProperties(Rect(0, 0, view.width, view.height)) to ink
        }
    }

    // The block is the laid-out text, which is a little larger than the glyphs it holds, by their bearing and by
    // the room that a line keeps above and below them. Any other place than where the view paints is farther.
    private fun assertEnclosesTightly(block: RectF, ink: Rect, textSizePx: Float) {
        val slackPx = textSizePx / 2
        assertThat(ink.left - block.left).describedAs("left").isBetween(-ROUNDING_PX, slackPx)
        assertThat(block.right - ink.right).describedAs("right").isBetween(-ROUNDING_PX, slackPx)
        assertThat(ink.top - block.top).describedAs("top").isBetween(-ROUNDING_PX, slackPx)
        assertThat(block.bottom - ink.bottom).describedAs("bottom").isBetween(-ROUNDING_PX, slackPx)
    }

    private fun <T> onMainThread(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    // endregion

    private companion object {
        const val HINT = "Hint"
        const val LONG_HINT = "A hint that is long enough to wrap over several lines of the field, gypsy jazz"
        const val TYPED = "Typed"
        const val TEXT_SIZE_SP = 18f
        const val FIELD_WIDTH_PX = 480
        const val FIELD_HEIGHT_PX = 160
        const val TALL_FIELD_PX = 640
        const val ROUNDING_PX = 1f
    }
}
