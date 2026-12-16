/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.View
import androidx.test.espresso.Espresso
import androidx.test.espresso.matcher.ViewMatchers
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.sdk.integration.RuntimeConfig
import com.datadog.android.sdk.integration.sessionreplay.BaseSessionReplayTest
import com.datadog.android.sdk.integration.sessionreplay.INITIAL_WAIT_MS
import com.datadog.android.sdk.utils.waitFor
import com.datadog.android.sessionreplay.RECORD_TYPE_FULL_SNAPSHOT
import com.datadog.android.sessionreplay.RECORD_TYPE_INCREMENTAL_SNAPSHOT
import com.datadog.android.sessionreplay.WIREFRAME_TYPE_TEXT
import com.datadog.tools.unit.ConditionWatcher
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import java.io.File
import java.io.FileOutputStream

/**
 * Takes a screenshot of the screen under test, renders the wireframes Session Replay recorded for it,
 * and reports how close the two are. Run [SrFidelityFixturesSuite] and open its `index.html` for
 * the four-screen summary. Gradle collects reports under the module's
 * `build/outputs/connected_android_test_additional_output` directory.
 * Direct instrumentation runs write to the app's external `files/sr-fidelity` directory.
 *
 * The screen is captured twice, [STABILITY_GAP_MS] apart. Blocks that changed in between (blinking
 * carets, ripples, progress indicators) are reported as unstable and left out of the scores.
 */
internal abstract class SrFidelityTestBase<R : Activity> : BaseSessionReplayTest<R>() {

    private class FullSnapshot(val wireframes: List<JsonObject>, val incrementalRecordCount: Int)

    private val previousAnimationScales = mutableMapOf<String, String>()

    @Before
    fun disableAnimations() {
        ANIMATION_SCALE_SETTINGS.forEach { setting ->
            previousAnimationScales[setting] = shell("settings get global $setting")
            shell("settings put global $setting 0")
        }
    }

    @After
    fun restoreAnimations() {
        previousAnimationScales.forEach { (setting, previous) ->
            if (previous.isEmpty() || previous == "null") {
                shell("settings delete global $setting")
            } else {
                shell("settings put global $setting $previous")
            }
        }
    }

    @Suppress("LongMethod")
    protected fun assessFidelity(screenName: String) {
        // Given
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val density = rule.activity.resources.displayMetrics.density
        var snapshot: FullSnapshot? = null
        ConditionWatcher {
            snapshot = latestFullSnapshot()
            snapshot != null
        }.doWait(timeoutMs = INITIAL_WAIT_MS)
        val fullSnapshot = checkNotNull(snapshot) { "Expected a full snapshot record" }
        val resources = awaitResources(fullSnapshot)
        val comparator = FidelityComparator(blockSizePx = (BLOCK_SIZE_DP * density).toInt())

        instrumentation.waitForIdleSync()
        val screenshot = takeScreenshot()
        val region = contentRegion(screenshot)
        Espresso.onView(ViewMatchers.isRoot()).perform(waitFor(STABILITY_GAP_MS))
        val secondScreenshot = takeScreenshot()
        val unstable = comparator.unstableBlocks(screenshot, secondScreenshot, region)
        secondScreenshot.recycle()

        // When
        val renderer = WireframeRenderer(density, resources)
        val rendered = renderer.render(fullSnapshot.wireframes, screenshot.width, screenshot.height)
        val textRects = fullSnapshot.wireframes
            .filter { it.get("type")?.asString == WIREFRAME_TYPE_TEXT }
            .map { renderer.visibleBoundsOf(it) }
        val result = comparator.compare(
            screenshot = screenshot,
            render = rendered.bitmap,
            region = region,
            unstable = unstable,
            textRects = textRects
        )
        screenshot.recycle()
        rendered.bitmap.recycle()

        // Then
        writeReport(screenName, fullSnapshot, rendered.unresolvedImageCount, region, density, result)
        result.sideBySide.recycle()
        assertThat(fullSnapshot.wireframes).isNotEmpty
        assertThat(region.isEmpty).isFalse()
    }

    // region Internal

    private fun takeScreenshot(): Bitmap {
        return checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()) {
            "Expected UiAutomation to take a screenshot"
        }
    }

    private fun shell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }.trim()
    }

    private fun latestFullSnapshot(): FullSnapshot? {
        val records = extractRecordsFromRequests(rule.getRequests(RuntimeConfig.sessionReplayEndpointUrl))
        val latestFullSnapshot = records
            .filter { it.get("type")?.asString == RECORD_TYPE_FULL_SNAPSHOT.toString() }
            .maxByOrNull { it.get("timestamp").asLong }
            ?: return null
        val wireframes = latestFullSnapshot.getAsJsonObject("data")
            .getAsJsonArray("wireframes")
            .map { it.asJsonObject }
        return FullSnapshot(
            wireframes = wireframes,
            incrementalRecordCount = records.count {
                it.get("type")?.asString == RECORD_TYPE_INCREMENTAL_SNAPSHOT.toString()
            }
        )
    }

    // Resources are uploaded separately from the segments, so they may land after the snapshot.
    // A resource that never arrives is reported as unresolved rather than failing the test.
    private fun awaitResources(snapshot: FullSnapshot): Map<String, ByteArray> {
        val expectedIds = snapshot.wireframes.mapNotNull { it.get("resourceId")?.asString }.toSet()
        var resources = emptyMap<String, ByteArray>()
        try {
            ConditionWatcher {
                resources = rule.getRequests(RuntimeConfig.sessionReplayEndpointUrl)
                    .flatMap { it.extractSrResources().entries }
                    .associate { it.key to it.value }
                resources.keys.containsAll(expectedIds)
            }.doWait(timeoutMs = RESOURCE_WAIT_MS)
        } catch (@Suppress("SwallowedException") _: ConditionWatcher.TimeoutException) {
            Log.w(TAG, "Missing resources: ${expectedIds - resources.keys}")
        }
        return resources
    }

    private fun contentRegion(screenshot: Bitmap): Rect {
        val region = Rect()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val content = rule.activity.findViewById<View>(android.R.id.content)
            val location = IntArray(2)
            content.getLocationOnScreen(location)
            region.set(location[0], location[1], location[0] + content.width, location[1] + content.height)
        }
        region.intersect(0, 0, screenshot.width, screenshot.height)
        return region
    }

    @Suppress("LongParameterList")
    private fun writeReport(
        screenName: String,
        snapshot: FullSnapshot,
        unresolvedImageCount: Int,
        region: Rect,
        density: Float,
        result: FidelityComparator.Result
    ) {
        val wireframeTypes = JsonObject()
        snapshot.wireframes
            .groupBy { it.get("type")?.asString.orEmpty() }
            .forEach { (type, wireframes) -> wireframeTypes.addProperty(type, wireframes.size) }
        val errorClasses = JsonObject()
        result.classCounts.forEach { (errorClass, count) -> errorClasses.addProperty(errorClass.name, count) }
        val legend = JsonObject()
        FidelityComparator.ErrorClass.entries.forEach { legend.addProperty(it.name, it.description) }

        val report = JsonObject().apply {
            addProperty("screen", screenName)
            addProperty("apiLevel", Build.VERSION.SDK_INT)
            addProperty("density", density)
            add("region", rectToJson(region, 1f))
            add("wireframes", wireframeTypes)
            addProperty("unresolvedImages", unresolvedImageCount)
            addProperty("incrementalRecordsIgnored", snapshot.incrementalRecordCount)
            addProperty("mismatchedBlockRatio", result.mismatchedBlockRatio)
            addProperty("meanDeltaE", result.meanDeltaE)
            addProperty("ssim", result.ssim)
            addProperty("unstableBlockRatio", result.unstableBlockRatio)
            add("errorClasses", errorClasses)
            add("legend", legend)
        }
        Log.i(TAG, report.toString())
        val directory = reportDirectory()
        File(directory, "$screenName.json").writeText(report.toString())
        File(directory, "$screenName.wireframes.json").writeText(
            JsonArray().apply { snapshot.wireframes.forEach(::add) }.toString()
        )
        FileOutputStream(File(directory, "$screenName.png")).use {
            result.sideBySide.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it)
        }
    }

    private fun rectToJson(rect: Rect, density: Float): JsonArray {
        return JsonArray().apply {
            listOf(rect.left, rect.top, rect.right, rect.bottom).forEach { add(it / density) }
        }
    }

    // endregion

    companion object {
        private const val TAG = "SrFidelity"
        private const val BLOCK_SIZE_DP = 8
        private const val RESOURCE_WAIT_MS = 10_000L

        // just over one caret blink phase (500 ms), so a blinking caret differs between the two screenshots
        private const val STABILITY_GAP_MS = 520L
        private const val PNG_QUALITY = 100
        private val ANIMATION_SCALE_SETTINGS = listOf(
            "window_animation_scale",
            "transition_animation_scale",
            "animator_duration_scale"
        )
    }
}

internal fun reportDirectory(): File {
    val runnerOutput = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val outputRoot = runnerOutput?.let { File(it) } ?: context.getExternalFilesDir(null) ?: context.cacheDir
    return File(outputRoot, "sr-fidelity").apply { mkdirs() }
}
