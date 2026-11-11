/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.benchmark.sample.config

internal enum class SyntheticsScenario(val value: String) {

    Profiling("profiling"),

    SessionReplay("sr"),

    SessionReplayCompose("sr_compose"),

    SessionReplayFeed("sr_feed"),

    SessionReplayComposeFeed("sr_compose_feed"),

    RumManual("rum_manual"),

    RumAuto("rum_auto"),

    Trace("trace"),

    LogsCustom("logs_custom"),

    LogsHeavyTraffic("logs_heavy_traffic"),

    Upload("upload"),

    Timeseries("timeseries");

    companion object {
        fun from(value: String): SyntheticsScenario? {
            return entries.firstOrNull { it.value == value }
        }
    }
}
