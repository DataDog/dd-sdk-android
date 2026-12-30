/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.rum

import android.app.Activity
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.Datadog
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.sdk.integration.RuntimeConfig
import com.datadog.android.sdk.rules.HandledRequest
import com.datadog.android.sdk.rules.RumMockServerActivityTestRule
import com.datadog.tools.unit.ConditionWatcher
import com.google.gson.JsonObject
import org.junit.Assert.assertTrue

internal fun currentRumContext(): Map<String, Any?> =
    (Datadog.getInstance() as FeatureSdkCore).getFeatureContext(Feature.RUM_FEATURE_NAME)

internal fun RumMockServerActivityTestRule<out Activity>.moveActivityToBackground() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
        instrumentation.callActivityOnPause(activity)
        instrumentation.callActivityOnStop(activity)
    }
    instrumentation.waitForIdleSync()
}

internal fun RumMockServerActivityTestRule<out Activity>.moveActivityToForeground() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
        instrumentation.callActivityOnStart(activity)
        instrumentation.callActivityOnResume(activity)
    }
    instrumentation.waitForIdleSync()
}

internal fun RumMockServerActivityTestRule<out Activity>.waitForTimeseriesEvents(expectedCount: Int): List<JsonObject> {
    var events = emptyList<JsonObject>()
    ConditionWatcher {
        events = timeseriesEvents()
        assertTrue(events.size >= expectedCount)
        true
    }.doWait(timeoutMs = RumTest.FINAL_WAIT_MS)
    return events
}

internal fun RumMockServerActivityTestRule<out Activity>.timeseriesEvents(): List<JsonObject> = rumEvents()
    .filter { it.get(TYPE_KEY)?.asString == TIMESERIES_TYPE }

internal fun RumMockServerActivityTestRule<out Activity>.rumEvents(): List<JsonObject> =
    getRequests(RuntimeConfig.rumEndpointUrl).rumEvents()

private fun List<HandledRequest>.rumEvents(): List<JsonObject> = flatMap { request ->
    request.textBody?.takeIf { it.isNotBlank() }?.let { rumPayloadToJsonList(it) }.orEmpty()
}

internal const val TYPE_KEY = "type"
private const val TIMESERIES_TYPE = "timeseries"
