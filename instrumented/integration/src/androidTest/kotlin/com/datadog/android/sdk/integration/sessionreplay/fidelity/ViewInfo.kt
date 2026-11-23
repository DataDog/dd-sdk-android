/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import com.datadog.android.sessionreplay.utils.DefaultViewIdentifierResolver

/**
 * A visible view of the screen under test. [wireframeId] is the identifier Session Replay gives the
 * primary wireframe of the view; [bounds] are the visible bounds in screenshot coordinates.
 */
internal class ViewInfo(
    val className: String,
    val wireframeId: Long,
    val bounds: Rect
)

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
            bounds = bounds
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
