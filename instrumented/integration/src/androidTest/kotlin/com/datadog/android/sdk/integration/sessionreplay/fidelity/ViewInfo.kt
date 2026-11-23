/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.datadog.android.sessionreplay.utils.DefaultViewIdentifierResolver
import com.google.android.material.textfield.TextInputLayout

/**
 * A visible view of the screen under test. [wireframeId] is the identifier Session Replay gives the
 * primary wireframe of the view; [bounds] are the visible bounds in screenshot coordinates, and
 * [properties] is what the view really looks like.
 */
internal class ViewInfo(
    val className: String,
    val wireframeId: Long,
    val bounds: Rect,
    val properties: ViewProperties
)

private const val MAX_BACKGROUND_INK_PIXELS = 4_000_000

/**
 * Collects the visible leaf views under [root]. Must be called on the main thread.
 */
internal fun collectLeafViews(root: View): List<ViewInfo> {
    val views = mutableListOf<ViewInfo>()
    collectLeafViews(root, views)
    return views
}

private fun collectLeafViews(view: View, into: MutableList<ViewInfo>) {
    if (!view.isShown) {
        return
    }
    if (view is ViewGroup && view.childCount > 0) {
        for (index in 0 until view.childCount) {
            collectLeafViews(view.getChildAt(index), into)
        }
        return
    }
    val bounds = view.visibleBoundsOnScreen() ?: return
    into.add(
        ViewInfo(
            className = view.javaClass.simpleName.ifEmpty { view.javaClass.name },
            wireframeId = DefaultViewIdentifierResolver.resolveViewId(view),
            bounds = bounds,
            properties = view.readProperties()
        )
    )
}

private fun View.visibleBoundsOnScreen(): Rect? {
    val visible = Rect()
    if (!getGlobalVisibleRect(visible) || visible.isEmpty) {
        return null
    }
    val inWindow = IntArray(2)
    val onScreen = IntArray(2)
    getLocationInWindow(inWindow)
    getLocationOnScreen(onScreen)
    visible.offset(onScreen[0] - inWindow[0], onScreen[1] - inWindow[1])
    return visible
}

private fun View.readProperties(): ViewProperties {
    val onScreen = IntArray(2)
    getLocationOnScreen(onScreen)
    val frame = Rect(onScreen[0], onScreen[1], onScreen[0] + width, onScreen[1] + height)
    return ViewProperties(
        frame = frame,
        isTransformed = rotation != 0f || scaleX != 1f || scaleY != 1f,
        text = (this as? TextView)?.readTextProperties(frame),
        backgroundInk = readBackgroundInk(frame)
    )
}

internal fun TextView.readTextProperties(frame: Rect): TextProperties {
    val textLayout = layout
    // the layout holds what is displayed, which differs from `text` for all caps or password fields
    val displayedText = textLayout?.text?.toString() ?: text?.toString().orEmpty()
    val shownHint = if (displayedText.isEmpty()) hintDrawnByView() else null
    val shownText = shownHint?.toString() ?: displayedText
    val color = if (displayedText.isEmpty()) hintTextColors?.defaultColor ?: currentTextColor else currentTextColor
    val block = when {
        textLayout == null || layoutDirection != View.LAYOUT_DIRECTION_LTR -> null
        shownHint != null -> blockOfHint(shownHint, textLayout, frame)
        displayedText.isNotEmpty() -> blockOf(textLayout, frame, topPadding = totalPaddingTop)
        else -> null
    }
    return TextProperties(shownText, color, textSize, block)
}

// A text input layout draws the hint of its edit text itself, though the edit text still reports it.
private fun TextView.hintDrawnByView(): CharSequence? {
    return hint?.takeIf { it.isNotEmpty() && !isInsideTextInputLayout() }
}

private fun View.isInsideTextInputLayout(): Boolean {
    return generateSequence(parent) { it.parent }.any { it is TextInputLayout }
}

// A view lays its hint out apart from its text, in a layout that is not public, so this lays it out
// the same way.
private fun TextView.blockOfHint(hint: CharSequence, textLayout: Layout, frame: Rect): RectF {
    val hintLayout = StaticLayout.Builder.obtain(hint, 0, hint.length, paint, textLayout.width)
        .setAlignment(textLayout.alignment)
        .setLineSpacing(lineSpacingExtra, lineSpacingMultiplier)
        .setIncludePad(includeFontPadding)
        .setMaxLines(if (maxLines >= 0) maxLines else Int.MAX_VALUE)
        .setBreakStrategy(breakStrategy)
        .setHyphenationFrequency(hyphenationFrequency)
        .build()
    // the room around the hint is shared out by the gravity, as the view does for its text
    val freeHeight = measuredHeight - compoundPaddingTop - compoundPaddingBottom - hintLayout.height
    val verticalOffset = when {
        freeHeight <= 0 -> 0
        gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.TOP -> 0
        gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.BOTTOM -> freeHeight
        else -> freeHeight shr 1
    }
    return blockOf(hintLayout, frame, topPadding = extendedPaddingTop + verticalOffset)
}

// The widest line and the whole height of what [shown] lays out, in screen pixels.
private fun TextView.blockOf(shown: Layout, frame: Rect, topPadding: Int): RectF {
    var left = Float.MAX_VALUE
    var right = 0f
    for (line in 0 until shown.lineCount) {
        left = minOf(left, shown.getLineLeft(line))
        right = maxOf(right, shown.getLineRight(line))
    }
    val originX = (frame.left + compoundPaddingLeft - scrollX).toFloat()
    val originY = (frame.top + topPadding - scrollY).toFloat()
    return RectF(originX + left, originY, originX + right, originY + shown.height)
}

// Draws the view's own background drawable, which already has the view's bounds and state, on a
// transparent bitmap and keeps where it paints. A copy would lose the tint of Material drawables.
private fun View.readBackgroundInk(frame: Rect): Rect? {
    val drawable = background ?: return null
    if (width == 0 || height == 0 || width * height > MAX_BACKGROUND_INK_PIXELS) {
        return null
    }
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    drawable.draw(Canvas(bitmap))
    val ink = inkBoundsOf(bitmap)
    bitmap.recycle()
    return ink?.apply { offset(frame.left, frame.top) }
}
