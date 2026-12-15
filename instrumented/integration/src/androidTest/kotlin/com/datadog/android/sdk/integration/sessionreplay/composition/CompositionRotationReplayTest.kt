/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.composition

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.sdk.integration.RuntimeConfig
import com.datadog.android.sdk.integration.sessionreplay.INITIAL_WAIT_MS
import com.datadog.android.sdk.integration.sessionreplay.InPlaceRotationReplayActivity
import com.datadog.android.sdk.integration.sessionreplay.RotationReplayActivity
import com.datadog.android.sdk.integration.sessionreplay.SessionReplaySegmentUtils.extractSrSegmentsAsJson
import com.datadog.android.sdk.rules.SessionReplayTestRule
import com.datadog.android.sessionreplay.RECORD_TYPE_FULL_SNAPSHOT
import com.datadog.android.sessionreplay.RECORD_TYPE_INCREMENTAL_SNAPSHOT
import com.datadog.android.sessionreplay.RECORD_TYPE_META
import com.datadog.android.sessionreplay.RECORD_TYPE_VIEW_END
import com.datadog.tools.unit.ConditionWatcher
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
internal class CompositionRotationReplayTest(private val recreateActivity: Boolean) {

    @get:Rule
    val rule = SessionReplayTestRule(
        if (recreateActivity) RotationReplayActivity::class.java else InPlaceRotationReplayActivity::class.java,
        keepRequests = true,
        trackingConsent = TrackingConsent.GRANTED,
        compositionEnabled = true
    )

    @After
    fun finishActivity() {
        onMain { resumedActivity()?.finish() }
    }

    @Test
    fun rotationDeltasReconstructTheFullCapture() {
        onMain { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        val portrait = awaitActivity(Configuration.ORIENTATION_PORTRAIT)
        val recording = "rotation"
        onMain {
            GlobalRumMonitor.get().startView(recording, recording)
            portrait.window.decorView.invalidate()
        }
        val (viewId, portraitOpening) = awaitFullCapture(portrait, RotationReplayActivity.PORTRAIT_TEXT)

        onMain { portrait.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        val landscape = awaitActivity(Configuration.ORIENTATION_LANDSCAPE)
        assertThat(portrait !== landscape).isEqualTo(recreateActivity)
        ConditionWatcher {
            onMain { landscape.window.decorView.invalidate() }
            val records = recordsByView().getValue(viewId)
            val sources = records.filter { it.recordType == RECORD_TYPE_INCREMENTAL_SNAPSHOT }
                .map { it.data.get("source").asInt }
            assertThat(sources)
                .describedAs("Incremental sources in the original RUM view")
                .contains(VIEWPORT_RESIZE, WIREFRAME_MUTATION)
            true
        }.doWait(timeoutMs = INITIAL_WAIT_MS)

        val referenceView = "rotated-reference"
        onMain {
            GlobalRumMonitor.get().startView(referenceView, referenceView)
            landscape.window.decorView.invalidate()
        }
        val (referenceViewId, referenceRecords) = awaitFullCapture(landscape, RotationReplayActivity.LANDSCAPE_TEXT)
        assertThat(referenceViewId).isNotEqualTo(viewId)
        ConditionWatcher {
            recordsByView().getValue(viewId).any { it.recordType == RECORD_TYPE_VIEW_END }
        }.doWait(timeoutMs = INITIAL_WAIT_MS)

        val records = recordsByView().getValue(viewId)
        assertThat(records.filter { it.recordType == RECORD_TYPE_FULL_SNAPSHOT }).hasSize(1)
        val resizeIndex = records.indexOfFirst { it.isIncremental(VIEWPORT_RESIZE) }
        assertThat(resizeIndex).isGreaterThan(records.indexOfFirst { it.recordType == RECORD_TYPE_FULL_SNAPSHOT })
        val resizeTimestamp = records[resizeIndex].get("timestamp").asLong
        val firstRotationMutation = records.indexOfFirst {
            it.get("timestamp").asLong >= resizeTimestamp &&
                (it.isIncremental(COMPOSITION_TREE_MUTATION) || it.isIncremental(WIREFRAME_MUTATION))
        }
        assertThat(firstRotationMutation).isGreaterThan(resizeIndex)

        val replayed = CaptureState().apply { records.forEach(::applyRecord) }
        val initial = CaptureState().apply { portraitOpening.forEach(::applyRecord) }
        val reference = CaptureState().apply { referenceRecords.forEach(::applyRecord) }
        assertThat(replayed.viewport).isNotEqualTo(initial.viewport)
        assertThat(replayed.viewport).isEqualTo(reference.viewport)
        assertThat(replayed.scene()).isEqualTo(reference.scene())
    }

    private fun awaitActivity(orientation: Int): RotationReplayActivity {
        var result: RotationReplayActivity? = null
        ConditionWatcher {
            onMain {
                result = resumedActivity()?.takeIf {
                    it.resources.configuration.orientation == orientation && it.window.decorView.isLaidOut
                }
            }
            result != null
        }.doWait(timeoutMs = INITIAL_WAIT_MS)
        return checkNotNull(result)
    }

    private fun resumedActivity(): RotationReplayActivity? = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED)
        .filterIsInstance<RotationReplayActivity>()
        .singleOrNull()

    private fun awaitFullCapture(
        activity: RotationReplayActivity,
        text: String
    ): Pair<String, List<JsonObject>> {
        lateinit var result: Pair<String, List<JsonObject>>
        ConditionWatcher {
            onMain { activity.window.decorView.invalidate() }
            recordsByView().entries.any { (viewId, records) ->
                val meta = records.firstOrNull { it.recordType == RECORD_TYPE_META }
                val full = records.firstOrNull { record ->
                    record.recordType == RECORD_TYPE_FULL_SNAPSHOT &&
                        record.data.objects("wireframes").any { it.get("text")?.asString == text }
                }
                if (meta != null && full != null) {
                    result = viewId to listOf(meta, full)
                    true
                } else {
                    false
                }
            }
        }.doWait(timeoutMs = INITIAL_WAIT_MS)
        return result
    }

    private fun recordsByView(): Map<String, List<JsonObject>> = rule.getRequests(
        RuntimeConfig.sessionReplayEndpointUrl
    )
        .flatMap { it.extractSrSegmentsAsJson() }
        .map { it.asJsonObject }
        .groupBy { it.getAsJsonObject("view").get("id").asString }
        .mapValues { (_, segments) ->
            segments.flatMap { it.objects("records") }.sortedBy { it.get("timestamp").asLong }
        }

    private fun onMain(action: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action)
    }

    private class CaptureState {
        private val layers = mutableMapOf<Long, JsonObject>()
        private val wireframes = mutableMapOf<Long, JsonObject>()
        private var rootId: Long = 0
        lateinit var viewport: Pair<Long, Long>
            private set

        fun applyRecord(record: JsonObject) {
            when (record.recordType) {
                RECORD_TYPE_META -> setViewport(record.data)
                RECORD_TYPE_FULL_SNAPSHOT -> applyFull(record.data)
                RECORD_TYPE_INCREMENTAL_SNAPSHOT -> when (record.data.get("source").asInt) {
                    VIEWPORT_RESIZE -> setViewport(record.data)
                    WIREFRAME_MUTATION -> applyWireframes(record.data)
                    COMPOSITION_TREE_MUTATION -> applyTree(record.data)
                }
            }
        }

        private fun setViewport(data: JsonObject) {
            viewport = data.get("width").asLong to data.get("height").asLong
        }

        private fun applyFull(data: JsonObject) {
            wireframes.clear()
            data.objects("wireframes").forEach { wireframes[it.id] = it.deepCopy() }
            val tree = data.getAsJsonObject("compositionTree")
            layers.clear()
            tree.objects("layers").forEach { layers[it.id] = it.deepCopy() }
            setRoot(tree.getAsJsonObject("root"))
        }

        private fun applyWireframes(data: JsonObject) {
            data.objects("removes").forEach { checkNotNull(wireframes.remove(it.id)) }
            data.objects("adds").forEach {
                val wireframe = it.getAsJsonObject("wireframe")
                wireframes[wireframe.id] = wireframe.deepCopy()
            }
            data.objects("updates").forEach { wireframes.getValue(it.id).applyFields(it) }
        }

        private fun applyTree(data: JsonObject) {
            data.getAsJsonArray("removes")?.forEach { checkNotNull(layers.remove(it.asLong)) }
            data.objects("adds").forEach { layers[it.id] = it.deepCopy() }
            data.objects("updates").forEach { layers.getValue(it.id).applyFields(it) }
            data.getAsJsonObject("root")?.let {
                layers.remove(rootId)
                setRoot(it)
            }
        }

        private fun setRoot(root: JsonObject) {
            rootId = root.id
            layers[rootId] = root.deepCopy()
        }

        fun scene(): JsonObject {
            val seenLayers = mutableSetOf<Long>()
            val seenWireframes = mutableSetOf<Long>()
            val scene = renderLayer(rootId, seenLayers, seenWireframes)
            assertThat(seenLayers).containsExactlyInAnyOrderElementsOf(layers.keys)
            assertThat(seenWireframes).containsExactlyInAnyOrderElementsOf(wireframes.keys)
            return scene
        }

        // The reference is a separate RUM view, so its IDs differ. Expand the ordered tree instead.
        private fun renderLayer(id: Long, seenLayers: MutableSet<Long>, seenWireframes: MutableSet<Long>): JsonObject {
            check(seenLayers.add(id))
            val layer = layers.getValue(id)
            return layer.withoutId().apply {
                val children = JsonArray()
                layer.objects("children").forEach { child ->
                    val node = when (child.get("type").asString) {
                        "layer" -> renderLayer(child.id, seenLayers, seenWireframes)
                        "wireframe" -> {
                            seenWireframes.add(child.id)
                            wireframes.getValue(child.id).withoutId()
                        }
                        else -> error("Unknown composition child: $child")
                    }
                    children.add(node)
                }
                add("children", children)
            }
        }
    }

    companion object {
        private const val WIREFRAME_MUTATION = 0
        private const val VIEWPORT_RESIZE = 4
        private const val COMPOSITION_TREE_MUTATION = 10

        private val JsonObject.recordType: Long get() = get("type").asLong
        private val JsonObject.data: JsonObject get() = getAsJsonObject("data")
        private val JsonObject.id: Long get() = get("id").asLong

        private fun JsonObject.isIncremental(source: Int): Boolean =
            recordType == RECORD_TYPE_INCREMENTAL_SNAPSHOT && data.get("source").asInt == source

        private fun JsonObject.objects(name: String): List<JsonObject> =
            getAsJsonArray(name)?.map { it.asJsonObject }.orEmpty()

        private fun JsonObject.withoutId(): JsonObject = deepCopy().apply { remove("id") }

        private fun JsonObject.applyFields(update: JsonObject) {
            update.entrySet().forEach { (name, value) ->
                if (value.isJsonNull) remove(name) else add(name, value.deepCopy())
            }
        }

        @JvmStatic
        @Parameterized.Parameters(name = "recreateActivity={0}")
        fun rotationModes(): List<Boolean> = listOf(false, true)
    }
}
