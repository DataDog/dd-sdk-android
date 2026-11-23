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
 * and reports how close the two are, down to the views that are off. Reports land in the app's
 * external files directory: `adb pull /sdcard/Android/data/<package>/files/sr-fidelity`.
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
        val views = collectViews()
        Espresso.onView(ViewMatchers.isRoot()).perform(waitFor(STABILITY_GAP_MS))
        val secondScreenshot = takeScreenshot()
        val unstable = comparator.unstableBlocks(screenshot, secondScreenshot, region)
        secondScreenshot.recycle()

        // When
        val renderer = WireframeRenderer(density, resources)
        val rendered = renderer.render(fullSnapshot.wireframes, screenshot.width, screenshot.height)
        val regionArea = region.width() * region.height()
        val visibleBounds = fullSnapshot.wireframes.associateWith { renderer.visibleBoundsOf(it) }
        val result = comparator.compare(
            screenshot = screenshot,
            render = rendered.bitmap,
            region = region,
            unstable = unstable,
            textRects = visibleBounds
                .filterKeys { it.get("type")?.asString == WIREFRAME_TYPE_TEXT }
                .values.toList(),
            coverRects = visibleBounds.values.filter { it.width() * it.height() < regionArea * BACKGROUND_AREA_RATIO }
        )
        val viewReports = attributeToViews(views, result.cells, fullSnapshot.wireframes, density)
        screenshot.recycle()
        rendered.bitmap.recycle()

        // Then
        writeReport(screenName, fullSnapshot, rendered.unresolvedImageCount, region, density, result, viewReports)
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

    private fun collectViews(): List<ViewInfo> {
        var views = emptyList<ViewInfo>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            views = collectLeafViews(rule.activity.findViewById(android.R.id.content))
        }
        return views
    }

    @Suppress("LongParameterList", "LongMethod")
    private fun writeReport(
        screenName: String,
        snapshot: FullSnapshot,
        unresolvedImageCount: Int,
        region: Rect,
        density: Float,
        result: FidelityComparator.Result,
        viewReports: List<ViewReport>
    ) {
        val wireframeTypes = JsonObject()
        snapshot.wireframes
            .groupBy { it.get("type")?.asString.orEmpty() }
            .forEach { (type, wireframes) -> wireframeTypes.addProperty(type, wireframes.size) }
        val errorClasses = JsonObject()
        result.classCounts.forEach { (errorClass, count) -> errorClasses.addProperty(errorClass.name, count) }
        val legend = JsonObject()
        FidelityComparator.ErrorClass.entries.forEach { legend.addProperty(it.name, it.description) }

        val worstViews = viewReports
            .filter { it.mismatchedBlocks > 0 }
            .sortedWith(compareByDescending<ViewReport> { it.mismatchedBlocks }.thenByDescending { it.meanDeltaE })
            .take(MAX_REPORTED_VIEWS)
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
            addProperty("uncoveredMissingBlocks", result.uncoveredMissingCount)
            add("worstViews", JsonArray().apply { worstViews.forEach { add(viewToJson(it, density)) } })
            add(
                "viewsWithoutOwnWireframe",
                JsonArray().apply {
                    viewReports.filter { it.ownWireframeTypes.isEmpty() }.take(MAX_REPORTED_VIEWS).forEach {
                        add(viewToJson(it, density))
                    }
                }
            )
            add("legend", legend)
        }
        Log.i(TAG, report.toString())
        worstViews.take(LOGGED_VIEWS).forEach {
            Log.i(TAG, "$screenName worst view: ${viewToJson(it, density)}")
        }

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.getExternalFilesDir(null) ?: context.cacheDir, REPORT_DIRECTORY).apply { mkdirs() }
        File(directory, "$screenName.json").writeText(report.toString())
        File(directory, "$screenName.wireframes.json").writeText(
            JsonArray().apply { snapshot.wireframes.forEach(::add) }.toString()
        )
        FileOutputStream(File(directory, "$screenName.png")).use {
            result.sideBySide.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it)
        }
    }

    private fun viewToJson(report: ViewReport, density: Float): JsonObject {
        return JsonObject().apply {
            addProperty("class", report.view.className)
            addProperty("wireframeId", report.view.wireframeId)
            add("boundsDp", rectToJson(report.view.bounds, density))
            add("ownWireframes", JsonArray().apply { report.ownWireframeTypes.forEach(::add) })
            addProperty("stableBlocks", report.stableBlocks)
            addProperty("mismatchedBlocks", report.mismatchedBlocks)
            addProperty("meanDeltaE", report.meanDeltaE)
            addProperty("dominantClass", report.dominantClass?.name)
            report.offsetDp?.let { (x, y) ->
                add("offsetDp", JsonArray().apply { add(x); add(y) })
            }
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
        private const val REPORT_DIRECTORY = "sr-fidelity"
        private const val BLOCK_SIZE_DP = 8
        private const val RESOURCE_WAIT_MS = 10_000L

        // just over one caret blink phase (500 ms), so a blinking caret differs between the two screenshots
        private const val STABILITY_GAP_MS = 520L
        private const val BACKGROUND_AREA_RATIO = 0.9
        private const val MAX_REPORTED_VIEWS = 10
        private const val LOGGED_VIEWS = 5
        private const val PNG_QUALITY = 100
        private val ANIMATION_SCALE_SETTINGS = listOf(
            "window_animation_scale",
            "transition_animation_scale",
            "animator_duration_scale"
        )
    }
}
