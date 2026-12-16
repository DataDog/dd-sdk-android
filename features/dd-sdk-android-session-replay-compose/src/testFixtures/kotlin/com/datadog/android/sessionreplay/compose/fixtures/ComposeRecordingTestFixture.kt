/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.fixtures

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsNode
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.compose.ComposeExtensionSupport
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.RootSemanticsNodeMapper
import com.datadog.android.sessionreplay.fixtures.SessionReplayRecordingTestFixture
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.sessionreplay.utils.AsyncJobStatusCallback
import com.datadog.android.sessionreplay.utils.DefaultColorStringFormatter
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.ImageWireframeHelper

/** Runs production Compose mappers and retains the encoded image resources. */
class ComposeRecordingTestFixture(context: Context, imagePrivacy: ImagePrivacy = ImagePrivacy.MASK_NONE) {
    private val recordingFixture = SessionReplayRecordingTestFixture(context, imagePrivacy)
    private val rootMapper = RootSemanticsNodeMapper(DefaultColorStringFormatter)
    private val viewMappers = ComposeExtensionSupport().getCustomViewMappers()
    private val mappedBitmaps = mutableListOf<Bitmap>()
    private val mappingContext = recordingFixture.mappingContext.let { base ->
        base.copy(imageWireframeHelper = BitmapRecordingHelper(base.imageWireframeHelper, mappedBitmaps))
    }

    val resources: Map<String, ByteArray> get() = recordingFixture.resources
    val pendingJobs: Int get() = recordingFixture.pendingJobs

    /** The bitmaps the mappers handed over to record, in mapping order. A reused snapshot is the same instance. */
    val bitmaps: List<Bitmap> get() = mappedBitmaps

    fun mapWireframes(view: ComposeView): List<MobileSegment.Wireframe> =
        viewMappers.first { it.supportsView(view) }.getUnsafeMapper().map(
            view,
            mappingContext,
            recordingFixture.callback,
            InternalLogger.UNBOUND
        )

    fun map(view: ComposeView): List<MobileSegment.Wireframe.ImageWireframe> =
        mapWireframes(view).filterIsInstance<MobileSegment.Wireframe.ImageWireframe>()

    fun map(root: SemanticsNode): List<MobileSegment.Wireframe.ImageWireframe> =
        rootMapper.createComposeWireframes(
            root,
            root.layoutInfo.density.density,
            mappingContext,
            recordingFixture.callback,
            InternalLogger.UNBOUND
        ).filterIsInstance<MobileSegment.Wireframe.ImageWireframe>()

    fun decode(wireframe: MobileSegment.Wireframe.ImageWireframe): Bitmap = recordingFixture.decode(wireframe)

    private class BitmapRecordingHelper(
        private val delegate: ImageWireframeHelper,
        private val bitmaps: MutableList<Bitmap>
    ) : ImageWireframeHelper by delegate {
        override fun createImageWireframeByBitmap(
            id: Long,
            globalBounds: GlobalBounds,
            bitmap: Bitmap,
            density: Float,
            isContextualImage: Boolean,
            imagePrivacy: ImagePrivacy,
            asyncJobStatusCallback: AsyncJobStatusCallback,
            clipping: MobileSegment.WireframeClip?,
            shapeStyle: MobileSegment.ShapeStyle?,
            border: MobileSegment.ShapeBorder?
        ): MobileSegment.Wireframe? {
            bitmaps.add(bitmap)
            return delegate.createImageWireframeByBitmap(
                id,
                globalBounds,
                bitmap,
                density,
                isContextualImage,
                imagePrivacy,
                asyncJobStatusCallback,
                clipping,
                shapeStyle,
                border
            )
        }
    }
}
