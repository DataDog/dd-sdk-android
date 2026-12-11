/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.flagsperf

import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.openfeature.asOpenFeatureProvider
import dev.openfeature.kotlin.sdk.Client
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.Value
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * Measures flag evaluation after the provider is ready. Each call is timed alone with [System.nanoTime].
 * The correctness check runs before the timed loop. A workflow with a wrong result gets no timed loop.
 */
internal class LookupBench(
    private val cfg: JSONObject,
    private val setup: BenchActivity.Setup,
    private val result: JSONObject
) {

    private val iterations = cfg.optInt("iterations", 100_000)
    private val warmup = cfg.optInt("warmup", 10_000)
    private var sink = 0

    fun run() {
        val provider = setup.client.asOpenFeatureProvider()
        val tInit = Marks.now()
        runBlocking {
            OpenFeatureAPI.setProviderAndWait(provider, initialContext = Contexts.openFeature(cfg.getJSONObject("context")))
        }
        result.put("time_to_ready_ms", (Marks.now() - tInit) / Marks.NS_PER_MS)
        val status = Contexts.statusName(OpenFeatureAPI.getStatus())
        result.put("provider_status", status)
        if (status != "READY") {
            result.put("error", "provider is not ready: no lookup is timed")
            return
        }
        result.put("track_exposures", cfg.optBoolean("trackExposures", true))
        result.put("timer_overhead_ns", timerOverhead())
        val client = OpenFeatureAPI.getClient()

        val types = JSONArray()
        cfg.optJSONArray("typeFlags")?.let { flags ->
            for (i in 0 until flags.length()) {
                val flag = flags.getJSONObject(i)
                val check = Lookups.details(client, flag)
                val correct = check.isNull("error_code")
                val entry = JSONObject().put("type", flag.getString("type")).put("flag", flag.getString("key"))
                    .put("check", check).put("correct", correct)
                if (correct) {
                    entry.put("openfeature", timeLoop { Lookups.callOpenFeature(client, flag) })
                    entry.put("flags_client", timeLoop { Lookups.callFlagsClient(setup.client, flag) })
                }
                types.put(entry)
            }
        }
        result.put("types", types)

        val workflows = JSONArray()
        cfg.optJSONArray("workflows")?.let { list ->
            for (i in 0 until list.length()) workflows.put(runWorkflow(client, list.getJSONObject(i)))
        }
        result.put("workflows", workflows)
        result.put("sink", sink)
    }

    private fun runWorkflow(client: Client, wf: JSONObject): JSONObject {
        val entry = JSONObject().put("name", wf.getString("name")).put("flag", wf.getString("key"))
        val tCtx = Marks.now()
        runBlocking { OpenFeatureAPI.setEvaluationContextAndWait(Contexts.openFeature(wf.getJSONObject("context"))) }
        entry.put("context_switch_ms", (Marks.now() - tCtx) / Marks.NS_PER_MS)
        val check = Lookups.details(client, wf)
        entry.put("check", check)
        val mismatches = JSONArray()
        if (wf.has("expectedVariant") && check.optString("variant") != wf.getString("expectedVariant")) {
            mismatches.put("variant: expected ${wf.getString("expectedVariant")}, got ${check.optString("variant")}")
        }
        if (wf.has("expectedValue") && !Lookups.sameValue(wf.get("expectedValue"), check.opt("value"))) {
            mismatches.put("value: expected ${wf.get("expectedValue")}, got ${check.opt("value")}")
        }
        if (!check.isNull("error_code")) mismatches.put("error: ${check.getString("error_code")}")
        entry.put("correct", mismatches.length() == 0).put("mismatches", mismatches)
        if (mismatches.length() == 0) entry.put("openfeature", timeLoop { Lookups.callOpenFeature(client, wf) })
        return entry
    }

    private inline fun timeLoop(call: () -> Any?): JSONObject {
        repeat(warmup) { sink += call().hashCode() }
        val samples = LongArray(iterations)
        val start = System.nanoTime()
        for (i in 0 until iterations) {
            val t = System.nanoTime()
            val value = call()
            samples[i] = System.nanoTime() - t
            sink += value.hashCode()
        }
        val totalNs = System.nanoTime() - start
        return Stats.summarize(samples).put("total_ms", totalNs / Marks.NS_PER_MS).put("iterations", iterations)
    }

    private fun timerOverhead(): Long {
        val samples = LongArray(10_000)
        for (i in samples.indices) {
            val t = System.nanoTime()
            samples[i] = System.nanoTime() - t
        }
        samples.sort()
        return samples[samples.size / 2]
    }
}

internal object Lookups {

    fun callOpenFeature(client: Client, flag: JSONObject): Any? {
        val key = flag.getString("key")
        return when (flag.getString("type")) {
            "boolean" -> client.getBooleanValue(key, false)
            "string" -> client.getStringValue(key, "__default__")
            "integer" -> client.getIntegerValue(key, Int.MIN_VALUE)
            "double" -> client.getDoubleValue(key, DOUBLE_DEFAULT)
            else -> client.getObjectValue(key, EMPTY_OBJECT)
        }
    }

    fun callFlagsClient(client: FlagsClient, flag: JSONObject): Any? {
        val key = flag.getString("key")
        return when (flag.getString("type")) {
            "boolean" -> client.resolveBooleanValue(key, false)
            "string" -> client.resolveStringValue(key, "__default__")
            "integer" -> client.resolveIntValue(key, Int.MIN_VALUE)
            "double" -> client.resolveDoubleValue(key, DOUBLE_DEFAULT)
            else -> client.resolveStructureValue(key, EMPTY_JSON)
        }
    }

    fun details(client: Client, flag: JSONObject): JSONObject {
        val key = flag.getString("key")
        val details: FlagEvaluationDetails<*> = when (flag.getString("type")) {
            "boolean" -> client.getBooleanDetails(key, false)
            "string" -> client.getStringDetails(key, "__default__")
            "integer" -> client.getIntegerDetails(key, Int.MIN_VALUE)
            "double" -> client.getDoubleDetails(key, DOUBLE_DEFAULT)
            else -> client.getObjectDetails(key, EMPTY_OBJECT)
        }
        val value = details.value
        return JSONObject()
            .put("value", if (value is Value) value.toString() else value)
            .put("variant", details.variant ?: JSONObject.NULL)
            .put("reason", details.reason ?: JSONObject.NULL)
            .put("error_code", details.errorCode?.name ?: JSONObject.NULL)
    }

    fun sameValue(expected: Any, actual: Any?): Boolean = when {
        actual == null -> false
        expected is Number && actual is Number -> expected.toDouble() == actual.toDouble()
        else -> expected.toString() == actual.toString()
    }

    // A finite sentinel: org.json rejects NaN.
    const val DOUBLE_DEFAULT = -1.0e9
    private val EMPTY_OBJECT = Value.Structure(emptyMap())
    private val EMPTY_JSON = JSONObject()
}

internal object Stats {
    fun summarize(samples: LongArray): JSONObject {
        val sorted = samples.copyOf().also { it.sort() }
        fun pct(p: Double) = sorted[((sorted.size - 1) * p).toInt()]
        return JSONObject()
            .put("unit", "ns")
            .put("min", sorted.first())
            .put("p50", pct(0.50))
            .put("p90", pct(0.90))
            .put("p99", pct(0.99))
            .put("p999", pct(0.999))
            .put("max", sorted.last())
            .put("mean", samples.average())
    }
}
