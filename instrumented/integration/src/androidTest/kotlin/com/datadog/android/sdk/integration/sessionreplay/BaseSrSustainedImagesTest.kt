/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay

import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.sdk.integration.RuntimeConfig
import com.datadog.android.sessionreplay.RECORD_TYPE_FULL_SNAPSHOT
import com.datadog.android.sessionreplay.RECORD_TYPE_INCREMENTAL_SNAPSHOT
import com.datadog.tools.unit.ConditionWatcher
import com.google.gson.JsonElement
import org.assertj.core.api.Assertions.assertThat

/**
 * Keeps the images of the screen changing for a sustained period, as capture outpaces drawing and compression, and
 * checks that images are still recorded once they stop changing, and optionally that the memory Session Replay keeps
 * for them stays bounded while they change.
 *
 * Session Replay drops a snapshot whose images are not processed within a second, so on a slow device images that keep
 * changing are never recorded, which is why the recorded images are only checked once they stop changing, on a screen
 * that shows every new image the test expects.
 */
internal abstract class BaseSrSustainedImagesTest<R : BaseSessionReplaySustainedImagesActivity> :
    BaseSessionReplayTest<R>() {

    protected fun assessBoundedMemoryWhileImagesKeepChanging(expectedNewImageCount: Int) {
        // Given
        val initialResourceIds = waitForFirstScreenImages()
        val baselineBytes = measureRetainedBytes()
        val maxRetainedGrowthBytes = maxRetainedGrowthBytes()

        // When / Then
        startChangingImages()
        // Each sample is checked as it is taken, so that unbounded growth fails the test before it exhausts memory.
        repeat(SAMPLE_COUNT) { sample ->
            SystemClock.sleep(SAMPLE_INTERVAL_MS)
            val retainedGrowthBytes = measureRetainedBytes() - baselineBytes
            Log.i(TAG, "sample=$sample retainedGrowthBytes=$retainedGrowthBytes")
            assertThat(retainedGrowthBytes)
                .describedAs("Expected the memory retained after ${sample + 1} s of changing images to stay bounded")
                .isLessThan(maxRetainedGrowthBytes)
        }
        stopChangingImages()

        // Then
        waitForNewImages(initialResourceIds, expectedNewImageCount)
    }

    protected fun assessRecordedImagesAfterImagesChange(expectedNewImageCount: Int) {
        // Given
        val initialResourceIds = waitForFirstScreenImages()

        // When
        startChangingImages()
        waitForImagesTicks(CHANGING_IMAGES_TICK_COUNT)
        stopChangingImages()

        // Then
        waitForNewImages(initialResourceIds, expectedNewImageCount)
    }

    // Each distinct image is recorded under its own resource id, so images that are lost or recorded blank fall short.
    private fun waitForFirstScreenImages(): Set<String> {
        var initialResourceIds = emptySet<String>()
        ConditionWatcher {
            initialResourceIds = recordedImageResourceIds()
            assertThat(initialResourceIds)
                .describedAs("Expected the images of the first screen to be recorded")
                .hasSizeGreaterThanOrEqualTo(BaseSessionReplaySustainedImagesActivity.SLOT_COUNT)
            true
        }.doWait(timeoutMs = INITIAL_WAIT_MS)
        return initialResourceIds
    }

    private fun startChangingImages() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { rule.activity.startChangingImages() }
    }

    private fun stopChangingImages() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { rule.activity.stopChangingImages() }
    }

    private fun waitForImagesTicks(tickCount: Int) {
        ConditionWatcher {
            var imagesTickCount = 0
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                imagesTickCount = rule.activity.imagesTickCount
            }
            assertThat(imagesTickCount)
                .describedAs("Expected the images to change $tickCount times")
                .isGreaterThanOrEqualTo(tickCount)
            true
        }.doWait(timeoutMs = INITIAL_WAIT_MS)
    }

    private fun waitForNewImages(initialResourceIds: Set<String>, expectedNewImageCount: Int) {
        ConditionWatcher {
            val newResourceIds = recordedImageResourceIds() - initialResourceIds
            assertThat(newResourceIds)
                .describedAs("Expected the images shown after they changed to be recorded")
                .hasSizeGreaterThanOrEqualTo(expectedNewImageCount)
            true
        }.doWait(timeoutMs = INITIAL_WAIT_MS)
    }

    private fun recordedImageResourceIds(): Set<String> {
        return extractRecordsFromRequests(rule.getRequests(RuntimeConfig.sessionReplayEndpointUrl))
            .flatMap { record ->
                val data = record.get("data")?.asJsonObject
                when (record.get("type")?.asString) {
                    RECORD_TYPE_FULL_SNAPSHOT.toString() ->
                        data?.getAsJsonArray("wireframes")?.toList().orEmpty()
                    RECORD_TYPE_INCREMENTAL_SNAPSHOT.toString() ->
                        data?.getAsJsonArray("adds")?.mapNotNull { it.asJsonObject.get("wireframe") }.orEmpty() +
                            data?.getAsJsonArray("updates")?.toList().orEmpty()
                    else -> emptyList<JsonElement>()
                }
            }
            .mapNotNull { it.asJsonObject.get("resourceId")?.asString }
            .toSet()
    }

    // Session Replay keeps the images waiting to be processed within a budget of 64 MB, or of a quarter of the Java
    // heap below API 26, plus the image it is processing. The bound leaves room for that and for the application.
    private fun maxRetainedGrowthBytes(): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            MAX_NATIVE_RETAINED_GROWTH_BYTES
        } else {
            Runtime.getRuntime().maxMemory() / 2
        }
    }

    // Bitmap pixels live in the native heap from API 26, and in the Java heap before.
    private fun measureRetainedBytes(): Long {
        val runtime = Runtime.getRuntime()
        repeat(GC_PASSES) {
            runtime.gc()
            // Give pending finalizers a chance to release memory before sampling.
            @Suppress("DEPRECATION")
            System.runFinalization()
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Debug.getNativeHeapAllocatedSize()
        } else {
            runtime.totalMemory() - runtime.freeMemory()
        }
    }

    private companion object {
        const val TAG = "SrSustainedImagesTest"
        const val CHANGING_IMAGES_TICK_COUNT = 20
        const val SAMPLE_COUNT = 20
        const val SAMPLE_INTERVAL_MS = 1000L
        const val GC_PASSES = 2
        const val MAX_NATIVE_RETAINED_GROWTH_BYTES = 128L * 1024 * 1024
    }
}
