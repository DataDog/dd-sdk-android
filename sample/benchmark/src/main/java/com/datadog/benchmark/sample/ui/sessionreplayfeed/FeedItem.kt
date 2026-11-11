/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.benchmark.sample.ui.sessionreplayfeed

import androidx.annotation.DrawableRes
import com.datadog.sample.benchmark.R

/**
 * One row of the Session Replay feed scenarios. The View and Compose feeds render the same rows so
 * their capture cost can be compared: a bitmap or vector icon, two lines of text and a checkbox.
 */
internal data class FeedItem(
    val title: String,
    val subtitle: String,
    @DrawableRes val iconRes: Int,
    val isChecked: Boolean
)

/** Resource name of the scrolling list in both feeds; the macrobenchmark looks it up by this id. */
internal const val FEED_LIST_RESOURCE_NAME = "feed"

internal fun feedItems(): List<FeedItem> = List(FEED_ITEM_COUNT) { index ->
    FeedItem(
        title = "Item ${index + 1}",
        subtitle = SUBTITLES[index % SUBTITLES.size],
        iconRes = if (index % 2 == 0) R.drawable.ic_dd_icon_rgb else R.drawable.ic_dd_icon_red,
        isChecked = index % CHECKED_EVERY == 0
    )
}

private const val FEED_ITEM_COUNT = 200
private const val CHECKED_EVERY = 3
private val SUBTITLES = listOf(
    "Short description",
    "A longer description that wraps onto a second line on most phone screens",
    "Updated a few minutes ago",
    "Tap to open the details for this entry"
)
