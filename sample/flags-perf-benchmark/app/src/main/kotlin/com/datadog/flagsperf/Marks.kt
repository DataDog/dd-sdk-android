/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.flagsperf

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Collects timestamps from the SDK threads. All times use [SystemClock.elapsedRealtimeNanos].
 */
internal object Marks {

    private val first = ConcurrentHashMap<String, Long>()
    private val events = CopyOnWriteArrayList<Pair<String, Long>>()
    private val values = ConcurrentHashMap<String, Any>()

    fun now(): Long = SystemClock.elapsedRealtimeNanos()

    fun mark(name: String, timeNs: Long = now()) {
        first.putIfAbsent(name, timeNs)
        if (events.size < MAX_EVENTS) events.add(name to timeNs)
    }

    fun put(name: String, value: Any) {
        values.putIfAbsent(name, value)
    }

    fun firstNs(name: String): Long? = first[name]

    /** Returns the first time of each mark, in ms relative to [originNs]. */
    fun toJson(originNs: Long): JSONObject {
        val marks = JSONObject()
        first.entries.sortedBy { it.value }.forEach { marks.put(it.key, msSince(originNs, it.value)) }
        val timeline = JSONArray()
        events.forEach { timeline.put(JSONArray().put(it.first).put(msSince(originNs, it.second))) }
        val info = JSONObject()
        values.forEach { (k, v) -> info.put(k, v) }
        return JSONObject().put("first_ms", marks).put("timeline_ms", timeline).put("info", info)
    }

    fun msSince(originNs: Long, timeNs: Long): Double = (timeNs - originNs) / NS_PER_MS

    private const val MAX_EVENTS = 500
    const val NS_PER_MS = 1_000_000.0
}
