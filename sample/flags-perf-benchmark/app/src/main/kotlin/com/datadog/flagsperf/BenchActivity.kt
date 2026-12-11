/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.flagsperf

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import com.datadog.android.Datadog
import com.datadog.android.DatadogSite
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.flags.Flags
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsClientEventListener
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.openfeature.asOpenFeatureProvider
import com.datadog.android.privacy.TrackingConsent
import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.OpenFeatureStatus
import dev.openfeature.kotlin.sdk.Value
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Runs one benchmark per process launch. The host script `scripts/flags_perf.py` starts it with a
 * base64 JSON config in the `cfg` extra, and reads `<runId>.json` from the external files directory.
 */
class BenchActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        val createNs = Marks.now()
        super.onCreate(savedInstanceState)
        val raw = intent.getStringExtra(EXTRA_CONFIG) ?: return finish()
        val cfg = JSONObject(String(Base64.decode(raw, Base64.DEFAULT)))
        val out = File(getExternalFilesDir(null), cfg.getString("runId") + ".json")
        val result = JSONObject()
            .put("runId", cfg.getString("runId"))
            .put("mode", cfg.getString("mode"))
            .put("sdk_version", BuildConfig.DD_SDK_VERSION)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL} API ${Build.VERSION.SDK_INT} ${Build.SUPPORTED_ABIS[0]}")
            .put("process_start_to_activity_create_ms", createNs / Marks.NS_PER_MS - processStartMs())

        // Customers usually set up the SDK on the main thread. The benchmark does the same.
        val setup = setUpSdk(cfg, result)
        thread(name = "flags-perf") {
            try {
                when (cfg.getString("mode")) {
                    MODE_STARTUP -> StartupBench(cfg, setup, result).run()
                    MODE_LOOKUP -> LookupBench(cfg, setup, result).run()
                    else -> result.put("error", "unknown mode")
                }
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                result.put("error", e.toString())
            }
            val tmp = File(out.path + ".tmp")
            tmp.writeText(result.toString())
            tmp.renameTo(out)
            runOnUiThread { finish() }
        }
    }

    private fun setUpSdk(cfg: JSONObject, result: JSONObject): Setup {
        val t0 = Marks.now()
        val configuration = Configuration.Builder(
            clientToken = cfg.getString("clientToken"),
            env = cfg.getString("env"),
            service = cfg.optString("service", "ffe-perf-android")
        ).useSite(DatadogSite.valueOf(cfg.optString("site", "STAGING"))).build()
        val core = Datadog.initialize(this, configuration, TrackingConsent.GRANTED)
            ?: error("Datadog.initialize returned null")
        val t1 = Marks.now()
        val timingCore = TimingSdkCore(core as InternalSdkCore)
        val flagsConfig = FlagsConfiguration.Builder()
            .useCustomFlagEndpoint(cfg.getString("precomputeEndpoint"))
            .trackExposures(cfg.optBoolean("trackExposures", true))
            .build()
        Flags.enable(flagsConfig, timingCore)
        val t2 = Marks.now()
        val client = FlagsClient.Builder(sdkCore = timingCore).build()
        val t3 = Marks.now()
        result.put(
            "setup_ms",
            JSONObject()
                .put("datadog_initialize", (t1 - t0) / Marks.NS_PER_MS)
                .put("flags_enable", (t2 - t1) / Marks.NS_PER_MS)
                .put("flags_client_build", (t3 - t2) / Marks.NS_PER_MS)
                .put("process_start_to_setup_start", t0 / Marks.NS_PER_MS - processStartMs())
        )
        return Setup(client, clientBuildStartNs = t2)
    }

    internal class Setup(val client: FlagsClient, val clientBuildStartNs: Long)

    private class StartupBench(val cfg: JSONObject, val setup: Setup, val result: JSONObject) {
        fun run() {
            val probe = cfg.getJSONObject("probeFlag")
            val firstFlags = AtomicBoolean(false)
            setup.client.onFirstFlags(
                FlagsClientEventListener {
                    val t = Marks.now()
                    if (firstFlags.compareAndSet(false, true)) {
                        Marks.mark("first_flags", t)
                        // The value the app can read at this moment, from the cache or the network.
                        val details = setup.client.resolve(probe.getString("key"), probeDefault(probe))
                        Marks.put("first_flags_probe_value", details.value.toString())
                        Marks.put("first_flags_probe_reason", details.reason?.name ?: "null")
                        Marks.put("first_flags_probe_error", details.errorCode?.name ?: "none")
                        Marks.mark("first_flags_probe_read")
                    }
                }
            )
            val context = Contexts.openFeature(cfg.getJSONObject("context"))
            val provider = setup.client.asOpenFeatureProvider()
            val t0 = Marks.now()
            Marks.mark("init_call", t0)
            runBlocking { OpenFeatureAPI.setProviderAndWait(provider, initialContext = context) }
            val tReady = Marks.now()
            Marks.mark("provider_ready_returned", tReady)
            val status = OpenFeatureAPI.getStatus()
            val ofDetails = Lookups.details(OpenFeatureAPI.getClient(), probe)
            result.put("provider_status", Contexts.statusName(status))
                .put("time_to_ready_ms", (tReady - t0) / Marks.NS_PER_MS)
                .put("probe_at_ready", ofDetails)
                .put("client_build_start_ms", Marks.msSince(t0, setup.clientBuildStartNs))
                .put("marks", Marks.toJson(t0))
        }
    }

    private fun processStartMs(): Double =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Process.getStartElapsedRealtime().toDouble()
        } else {
            SystemClock.elapsedRealtime().toDouble()
        }

    companion object {
        const val EXTRA_CONFIG = "cfg"
        const val MODE_STARTUP = "startup"
        const val MODE_LOOKUP = "lookup"

        internal fun probeDefault(flag: JSONObject): Any = when (flag.getString("type")) {
            "boolean" -> false
            "string" -> "__default__"
            "integer" -> Int.MIN_VALUE
            "double" -> Lookups.DOUBLE_DEFAULT
            else -> JSONObject()
        }
    }
}

internal object Contexts {
    // R8 renames the status classes, so toString() is not readable in a release build.
    fun statusName(status: OpenFeatureStatus): String = when (status) {
        is OpenFeatureStatus.Ready -> "READY"
        is OpenFeatureStatus.Error -> "ERROR: ${status.error.errorCode()}"
        is OpenFeatureStatus.Stale -> "STALE"
        is OpenFeatureStatus.Reconciling -> "RECONCILING"
        else -> "OTHER"
    }

    /** Maps a JSON context `{targetingKey, attributes}` to an OpenFeature context, keeping the JSON value types. */
    fun openFeature(json: JSONObject): ImmutableContext {
        val attributes = mutableMapOf<String, Value>()
        json.optJSONObject("attributes")?.let { attrs ->
            attrs.keys().forEach { key -> attributes[key] = toValue(attrs.get(key)) }
        }
        return ImmutableContext(targetingKey = json.getString("targetingKey"), attributes = attributes)
    }

    private fun toValue(raw: Any): Value = when (raw) {
        is Boolean -> Value.Boolean(raw)
        is Int -> Value.Integer(raw)
        is Long -> Value.Double(raw.toDouble())
        is Double -> Value.Double(raw)
        is Number -> Value.Double(raw.toDouble())
        else -> Value.String(raw.toString())
    }
}
