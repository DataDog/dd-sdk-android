/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.benchmark.sample.activities.scenarios

import android.os.Bundle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.datadog.benchmark.sample.ui.sessionreplayfeed.FeedAdapter
import com.datadog.benchmark.sample.ui.sessionreplayfeed.feedItems
import com.datadog.sample.benchmark.R

/** A long View-based list for measuring Session Replay's scrolling cost. */
internal class SessionReplayFeedScenarioActivity : BaseScenarioActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        benchmarkActivityComponent.inject(this)
        setContentView(R.layout.activity_session_replay_feed)
        findViewById<RecyclerView>(R.id.feed).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = FeedAdapter(feedItems())
        }
    }
}
