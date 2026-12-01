/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.mappers.semantics

import android.view.View
import androidx.annotation.UiThread
import androidx.compose.ui.graphics.toAndroidRectF
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.graphics.toRect
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.compose.internal.data.UiContext
import com.datadog.android.sessionreplay.compose.internal.utils.ComposeWindowOffset
import com.datadog.android.sessionreplay.compose.internal.utils.SemanticsUtils
import com.datadog.android.sessionreplay.compose.internal.utils.withinComposeBenchmarkSpan
import com.datadog.android.sessionreplay.internal.TouchPrivacyManager
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.sessionreplay.recorder.MappingContext
import com.datadog.android.sessionreplay.utils.AsyncJobStatusCallback
import com.datadog.android.sessionreplay.utils.ColorStringFormatter

internal class RootSemanticsNodeMapper(
    colorStringFormatter: ColorStringFormatter,
    private val semanticsUtils: SemanticsUtils = SemanticsUtils(),
    private val semanticsNodeMapper: Map<Role, SemanticsNodeMapper> = mapOf(
        Role.RadioButton to RadioButtonSemanticsNodeMapper(colorStringFormatter, semanticsUtils),
        Role.Tab to TabSemanticsNodeMapper(colorStringFormatter, semanticsUtils),
        Role.Button to ButtonSemanticsNodeMapper(colorStringFormatter, semanticsUtils),
        Role.Image to ImageSemanticsNodeMapper(colorStringFormatter, semanticsUtils),
        Role.Checkbox to CheckboxSemanticsNodeMapper(colorStringFormatter, semanticsUtils),
        Role.Switch to SwitchSemanticsNodeMapper(colorStringFormatter, semanticsUtils)
    ),
    // Text doesn't have a role in semantics, so it should be a fallback mapper.
    private val textSemanticsNodeMapper: TextSemanticsNodeMapper = TextSemanticsNodeMapper(
        colorStringFormatter,
        semanticsUtils
    ),
    private val textFieldSemanticsNodeMapper: TextFieldSemanticsNodeMapper = TextFieldSemanticsNodeMapper(
        colorStringFormatter,
        semanticsUtils
    ),
    private val containerSemanticsNodeMapper: ContainerSemanticsNodeMapper = ContainerSemanticsNodeMapper(
        colorStringFormatter,
        semanticsUtils
    ),
    private val composeHiddenMapper: ComposeHiddenMapper = ComposeHiddenMapper(
        colorStringFormatter,
        semanticsUtils
    ),
    private val sliderSemanticsNodeMapper: SliderSemanticsNodeMapper = SliderSemanticsNodeMapper(
        colorStringFormatter,
        semanticsUtils
    )
) {

    @UiThread
    internal fun createComposeWireframes(
        semanticsNode: SemanticsNode,
        density: Float,
        mappingContext: MappingContext,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        internalLogger: InternalLogger,
        windowOffset: ComposeWindowOffset = ComposeWindowOffset.NONE
    ): List<MobileSegment.Wireframe> {
        val wireframes = mutableListOf<MobileSegment.Wireframe>()
        withinComposeBenchmarkSpan(ROOT_NODE_SPAN_NAME, true) {
            createComposerWireframes(
                semanticsNode = semanticsNode,
                wireframes = wireframes,
                touchPrivacyManager = mappingContext.touchPrivacyManager,
                // Positions must be correct from creation (see UiContext.windowOffset), since
                // wireframes can be mutated in place later by async resource resolution (e.g.
                // ImageWireframe.resourceId); translating them after the fact would silently
                // detach those updates. See RUM-16362.
                parentUiContext = UiContext(
                    parentContentColor = null,
                    density = density,
                    imagePrivacy = mappingContext.imagePrivacy,
                    textAndInputPrivacy = mappingContext.textAndInputPrivacy,
                    imageWireframeHelper = mappingContext.imageWireframeHelper,
                    windowOffset = windowOffset
                ),
                asyncJobStatusCallback = asyncJobStatusCallback,
                mappingContext = mappingContext,
                internalLogger = internalLogger
            )
        }
        return wireframes
    }

    @Suppress("ReturnCount")
    @UiThread
    private fun createComposerWireframes(
        semanticsNode: SemanticsNode,
        touchPrivacyManager: TouchPrivacyManager,
        wireframes: MutableList<MobileSegment.Wireframe>,
        parentUiContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        mappingContext: MappingContext,
        internalLogger: InternalLogger
    ) {
        if (semanticsUtils.isNodePositionUnavailable(semanticsNode)) {
            // If we cant get the real position, we skip the node.
            // This is to prevent visual artifacts of leaf nodes at 0,0 in the replays.
            return
        }

        // If Hidden node is detected, add placeholder wireframe and return
        if (semanticsUtils.isNodeHidden(semanticsNode)) {
            addHiddenWireframe(semanticsNode, parentUiContext, asyncJobStatusCallback, internalLogger, wireframes)
            return
        }

        val interopView = semanticsUtils.getInteropView(semanticsNode)
        if (interopView != null) {
            addInteropWireframes(interopView, mappingContext, wireframes)
            return
        }

        val mapper = getSemanticsNodeMapper(semanticsNode)
        updateTouchOverrideAreas(touchPrivacyManager, semanticsNode, parentUiContext.windowOffset)
        withinComposeBenchmarkSpan(
            mapper::class.java.simpleName,
            isContainer = mapper is ContainerSemanticsNodeMapper
        ) {
            val semanticsWireframe = mapper.map(
                semanticsNode = semanticsNode,
                parentContext = parentUiContext,
                asyncJobStatusCallback = asyncJobStatusCallback,
                internalLogger = internalLogger
            )
            val currentUiContext = semanticsWireframe?.uiContext ?: parentUiContext
            semanticsWireframe?.let {
                wireframes.addAll(stampComposeTagIfPresent(semanticsNode, it.wireframes, parentUiContext))
            }
            semanticsNode.children.forEach {
                createComposerWireframes(
                    semanticsNode = it,
                    touchPrivacyManager = touchPrivacyManager,
                    wireframes = wireframes,
                    parentUiContext = currentUiContext,
                    asyncJobStatusCallback = asyncJobStatusCallback,
                    mappingContext = mappingContext,
                    internalLogger = internalLogger
                )
            }
        }
    }

    @UiThread
    private fun addHiddenWireframe(
        semanticsNode: SemanticsNode,
        parentUiContext: UiContext,
        asyncJobStatusCallback: AsyncJobStatusCallback,
        internalLogger: InternalLogger,
        wireframes: MutableList<MobileSegment.Wireframe>
    ) {
        composeHiddenMapper.map(
            semanticsNode,
            parentUiContext,
            asyncJobStatusCallback,
            internalLogger
        )?.let {
            wireframes.addAll(it.wireframes)
        }
    }

    @UiThread
    private fun addInteropWireframes(
        interopView: View,
        mappingContext: MappingContext,
        wireframes: MutableList<MobileSegment.Wireframe>
    ) {
        // Already screen-absolute (getLocationOnScreen internally) — no offset needed.
        wireframes.addAll(mappingContext.interopViewCallback.map(interopView, mappingContext))
    }

    private fun getSemanticsNodeMapper(
        semanticsNode: SemanticsNode
    ): SemanticsNodeMapper {
        val role = semanticsNode.config.getOrNull(SemanticsProperties.Role)
        return semanticsNodeMapper[role] ?: when {
            isTextFieldNode(semanticsNode) -> textFieldSemanticsNodeMapper
            isTextNode(semanticsNode) -> textSemanticsNodeMapper
            isSliderNode(semanticsNode) -> sliderSemanticsNodeMapper
            else -> containerSemanticsNodeMapper
        }
    }

    private fun isTextNode(semanticsNode: SemanticsNode): Boolean {
        // Some text semantics nodes don't have an explicit `Role` but the text exists in the config
        return semanticsNode.config.getOrNull(SemanticsProperties.Text)?.isNotEmpty() == true
    }

    private fun isTextFieldNode(semanticsNode: SemanticsNode): Boolean {
        return semanticsNode.config.contains(SemanticsActions.SetText)
    }

    private fun isSliderNode(semanticsNode: SemanticsNode): Boolean {
        return semanticsUtils.getProgressBarRangeInfo(semanticsNode) != null
    }

    @UiThread
    private fun updateTouchOverrideAreas(
        touchPrivacyManager: TouchPrivacyManager,
        semanticsNode: SemanticsNode,
        windowOffset: ComposeWindowOffset
    ) {
        semanticsUtils.getTouchPrivacyOverride(semanticsNode)?.let { touchPrivacy ->
            // boundsInRoot is root-relative; offset it like wireframes so touch redaction stays aligned.
            val viewArea = semanticsNode.boundsInRoot.toAndroidRectF().toRect().apply {
                offset(windowOffset.xPx, windowOffset.yPx)
            }
            touchPrivacyManager.addTouchOverrideArea(viewArea, touchPrivacy)
        }
    }

    /**
     * Stamps `permanentId` on the outermost wireframe of a `datadogComposeTag`-tagged node.
     *
     * Only the first wireframe is stamped: a tagged composable can produce several (a background
     * shape plus its text, for instance), and a duplicated `permanentId` would make the
     * correlating CSS selector match more than one element.
     *
     * When a tagged node produces no wireframes of its own (for example an unstyled structural
     * `Box` or `Column` with no background modifier), synthesizes a single transparent
     * [MobileSegment.Wireframe.ShapeWireframe] with the node's bounds so the `permanentId` is
     * still emitted without requiring callers to inject a transparent background modifier.
     */
    private fun stampComposeTagIfPresent(
        semanticsNode: SemanticsNode,
        wireframes: List<MobileSegment.Wireframe>,
        parentUiContext: UiContext
    ): List<MobileSegment.Wireframe> {
        val tag = semanticsUtils.getDatadogComposeTag(semanticsNode)
        return if (tag.isNullOrBlank()) {
            wireframes
        } else {
            val permanentId = composePermanentIdFor(tag)
            when (val first = wireframes.firstOrNull()) {
                null -> synthesizeTaggedWireframe(semanticsNode, parentUiContext, permanentId)
                is MobileSegment.Wireframe.ImageWireframe ->
                    // DefaultImageWireframeHelper mutates resourceId/isEmpty on the original
                    // ImageWireframe when async bitmap resolution finishes; copying it would
                    // detach those updates. Prepend a transparent tagged ShapeWireframe so the
                    // original ImageWireframe reference stays intact.
                    if (first.width > 0 && first.height > 0) {
                        val candidateId = semanticsNode.id.toLong() shl SEMANTICS_ID_BIT_SHIFT
                        val wireframeId = if (candidateId != first.id) candidateId else first.id.inv()
                        listOf(
                            createTransparentComposeTagWireframe(
                                id = wireframeId,
                                x = first.x,
                                y = first.y,
                                width = first.width,
                                height = first.height,
                                permanentId = permanentId
                            )
                        ) + wireframes
                    } else {
                        wireframes
                    }
                else -> wireframes.mapIndexed { index, wireframe ->
                    if (index == 0) wireframe.copyWithComposePermanentId(permanentId) else wireframe
                }
            }
        }
    }

    private fun synthesizeTaggedWireframe(
        semanticsNode: SemanticsNode,
        parentUiContext: UiContext,
        permanentId: String
    ): List<MobileSegment.Wireframe> {
        val bounds = semanticsUtils.resolveInnerBounds(semanticsNode, parentUiContext.windowOffset)
        return if (bounds.width > 0 && bounds.height > 0) {
            listOf(
                createTransparentComposeTagWireframe(
                    id = semanticsNode.id.toLong() shl SEMANTICS_ID_BIT_SHIFT,
                    x = bounds.x,
                    y = bounds.y,
                    width = bounds.width,
                    height = bounds.height,
                    permanentId = permanentId
                )
            )
        } else {
            emptyList()
        }
    }

    companion object {
        private const val ROOT_NODE_SPAN_NAME = "RootNode"
        private const val SEMANTICS_ID_BIT_SHIFT = 32
    }
}
