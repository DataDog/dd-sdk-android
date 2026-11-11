/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.benchmark.sample.macrobenchmark

import com.datadog.benchmark.DatadogBaseMeter

/** Replaces the synthetics meter in Macrobenchmark runs, which collect their own metrics. */
internal class NoOpDatadogMeter : DatadogBaseMeter {
    override fun startMeasuring() = Unit

    override fun stopMeasuring() = Unit
}
