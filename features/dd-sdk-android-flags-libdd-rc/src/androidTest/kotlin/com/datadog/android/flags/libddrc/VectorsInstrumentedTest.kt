/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.libddrc

import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs every vector on a device, with the fixtures packaged as test assets. */
@RunWith(AndroidJUnit4::class)
class VectorsInstrumentedTest {

    @Test
    fun allVectorsMatchLibddRc() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val results = VectorRunner { path -> assets.open(path).use { it.readBytes() } }.runAll()
        Log.i(TAG, "ABI=${Build.SUPPORTED_ABIS.first()} SDK=${Build.VERSION.SDK_INT}")
        val failed = VectorRunner.report(results) { Log.i(TAG, it) }
        assertEquals(20, results.size)
        assertTrue("failed: ${failed.map { it.name }}", failed.isEmpty())
    }

    private companion object {
        const val TAG = "LibddRcVectors"
    }
}
