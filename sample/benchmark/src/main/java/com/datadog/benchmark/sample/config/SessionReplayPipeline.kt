/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.benchmark.sample.config

/** The Session Replay recorder used by an instrumented run. */
internal enum class SessionReplayPipeline(val value: String) {

    Legacy("legacy"),

    Composition("composition");

    companion object {
        fun from(value: String): SessionReplayPipeline? {
            return entries.firstOrNull { it.value == value }
        }
    }
}
