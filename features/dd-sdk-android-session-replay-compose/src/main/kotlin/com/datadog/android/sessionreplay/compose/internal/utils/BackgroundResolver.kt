/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.Density
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.compose.internal.utils.SemanticsUtils.Companion.COLOR_UNSPECIFIED
import com.datadog.android.sessionreplay.utils.GlobalBounds

@Suppress("TooManyFunctions") // Each function resolves one distinct modifier-chain property.
internal class BackgroundResolver(
    private val reflectionUtils: ReflectionUtils,
    private val innerBoundsOf: (SemanticsNode, ComposeWindowOffset) -> GlobalBounds,
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND
) {
    internal fun resolveBackgroundInfo(
        semanticsNode: SemanticsNode,
        windowOffset: ComposeWindowOffset = ComposeWindowOffset.NONE
    ): List<BackgroundInfo> {
        val backgroundInfoList = mutableListOf<BackgroundInfo>()
        // CurrentBackgroundInfo is to store bounds, color and shape information in sequence of modifiers.
        var currentBackgroundInfo = BackgroundInfo()
        val modifierInfoList = semanticsNode.layoutInfo.getModifierInfo()
        var currentBounds: GlobalBounds = resolveOuterBounds(semanticsNode, modifierInfoList, windowOffset)
        // If the currentBounds is already invalid, return with the existing wireframes
        if (currentBounds.width <= 0 || currentBounds.height <= 0) {
            return backgroundInfoList
        }
        val density = semanticsNode.layoutInfo.density
        // Iterate all the modifiers in user calling sequence, when meet:
        // -> clip(): calculate the corner radius and update `currentBackgroundInfo`
        // -> padding(): shrink the bounds from the previous bounds and update `currentBackgroundInfo`
        // -> background(): retrieve the color and use `currentBackgroundInfo` to generate wireframes,
        //                  then reset `currentBackgroundInfo`.
        modifierInfoList.forEach { modifierInfo ->
            if (reflectionUtils.isBackgroundElement(modifierInfo.modifier)) {
                val color = resolveBackgroundElementColor(modifierInfo.modifier)
                currentBackgroundInfo = currentBackgroundInfo.copy(globalBounds = currentBounds, color = color)
                backgroundInfoList.add(currentBackgroundInfo)
                currentBackgroundInfo = BackgroundInfo()
            } else if (reflectionUtils.isPaddingElement(modifierInfo.modifier)) {
                currentBounds = shrinkBounds(modifierInfo.modifier, currentBounds)
                currentBackgroundInfo = currentBackgroundInfo.copy(globalBounds = currentBounds)
            } else if (isGraphicsLayerModifier(modifierInfo.modifier)) {
                val shape = (modifierInfo.modifier as InspectableValue).inspectableElements
                    .firstOrNull { it.name == SHAPE_PROPERTY_NAME }
                    ?.value as? Shape
                val cornerRadius = shape?.let { resolveCornerRadius(it, currentBounds, density) } ?: 0f
                currentBackgroundInfo = currentBackgroundInfo.copy(cornerRadius = cornerRadius)
            }
        }
        return backgroundInfoList
    }

    internal fun resolveBackgroundColor(semanticsNode: SemanticsNode): Long? =
        resolveBackgroundColor(semanticsNode.layoutInfo.getModifierInfo())

    internal fun resolveBackgroundColor(modifiers: List<ModifierInfo>): Long? {
        val topmostBackground =
            modifiers.lastOrNull { modifierInfo ->
                reflectionUtils.isBackgroundElement(modifierInfo.modifier)
            }
        return topmostBackground?.let { resolveBackgroundElementColor(it.modifier) }
    }

    internal fun resolveBackgroundShape(semanticsNode: SemanticsNode): Shape? =
        resolveBackgroundShape(semanticsNode.layoutInfo.getModifierInfo())

    internal fun resolveBackgroundShape(modifiers: List<ModifierInfo>): Shape? {
        val backgroundModifier = modifiers.lastOrNull {
            reflectionUtils.isBackgroundElement(it.modifier)
        }?.modifier
        return backgroundModifier?.let { reflectionUtils.getShape(it) }
    }

    /**
     * `graphicsLayer` exposes `shape` by name through [InspectableValue.inspectableElements] - the
     * same public, tooling-sanctioned mechanism `GranularComposeDecomposer` uses for the same
     * modifier, rather than direct-field reflection.
     */
    private fun isGraphicsLayerModifier(modifier: Modifier): Boolean =
        modifier is InspectableValue && modifier.nameFallback == GRAPHICS_LAYER_NAME_FALLBACK

    internal fun resolveCornerRadius(shape: Shape, currentBounds: GlobalBounds, density: Density): Float {
        val size = Size(
            currentBounds.width.toFloat() * density.density,
            currentBounds.height.toFloat() * density.density
        )
        // We only have a single value for corner radius, so we default to using the
        // top left (i.e.: topStart) corner's value and apply it to all corners
        return if (shape is RoundedCornerShape) {
            shape.topStart.toPx(size, density) / density.density
        } else {
            0f
        }
    }

    private fun resolveOuterBounds(
        semanticsNode: SemanticsNode,
        modifierInfoList: List<ModifierInfo>,
        windowOffset: ComposeWindowOffset
    ): GlobalBounds {
        var currentBounds = innerBoundsOf(semanticsNode, windowOffset)
        modifierInfoList.forEach {
            if (!reflectionUtils.isPaddingElement(it.modifier)) return@forEach
            val top = reflectionUtils.getTopPadding(it.modifier)
            val start = reflectionUtils.getStartPadding(it.modifier)
            val end = reflectionUtils.getEndPadding(it.modifier)
            val bottom = reflectionUtils.getBottomPadding(it.modifier)
            currentBounds = GlobalBounds(
                x = currentBounds.x - start.toLong(),
                y = currentBounds.y - top.toLong(),
                width = currentBounds.width + (end + start).toLong(),
                height = currentBounds.height + (bottom + top).toLong()
            )
        }
        return currentBounds
    }

    private fun shrinkBounds(modifier: Modifier, currentBounds: GlobalBounds): GlobalBounds {
        val top = reflectionUtils.getTopPadding(modifier)
        val start = reflectionUtils.getStartPadding(modifier)
        val end = reflectionUtils.getEndPadding(modifier)
        val bottom = reflectionUtils.getBottomPadding(modifier)
        return GlobalBounds(
            x = currentBounds.x + start.toLong(),
            y = currentBounds.y + top.toLong(),
            width = currentBounds.width - (end + start).toLong(),
            height = currentBounds.height - (bottom + top).toLong()
        )
    }

    private fun resolveBackgroundElementColor(modifier: Modifier): Long? {
        val rawColor = reflectionUtils.getColor(modifier)
        val alpha = reflectionUtils.getAlpha(modifier)
        if (rawColor != null && rawColor != COLOR_UNSPECIFIED) {
            return applyAlphaToColor(rawColor, alpha)
        }
        return resolveBrushColor(modifier, alpha)
    }

    private fun resolveBrushColor(modifier: Modifier, alpha: Float?): Long? {
        val brush = reflectionUtils.getBrush(modifier) ?: return null
        val colors = reflectionUtils.getBrushColors(brush)
        return when {
            colors == null -> {
                logBrushIssue(brush, InternalLogger.Level.INFO) {
                    "Unsupported Brush type for Compose background: ${brush.javaClass.name}"
                }
                null
            }
            colors.isEmpty() -> {
                logBrushIssue(brush, InternalLogger.Level.WARN) {
                    "Known Brush type but failed to read color list via reflection: ${brush.javaClass.name}"
                }
                null
            }
            else -> {
                @Suppress("UnsafeThirdPartyFunctionCall")
                applyAlphaToColor(colors.first().value.toLong(), alpha)
            }
        }
    }

    // alpha <= 0f is treated as invisible: returns COLOR_UNSPECIFIED so convertColor produces null fill
    private fun applyAlphaToColor(colorValue: Long, alpha: Float?): Long {
        return when {
            alpha == null || alpha >= 1f -> colorValue
            alpha <= 0f -> COLOR_UNSPECIFIED
            else -> {
                val color = Color(colorValue.toULong())
                color.copy(alpha = color.alpha * alpha).value.toLong()
            }
        }
    }

    private fun logBrushIssue(brush: Any, level: InternalLogger.Level, messageBuilder: () -> String) {
        internalLogger.log(
            level = level,
            targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            messageBuilder = messageBuilder,
            onlyOnce = true,
            additionalProperties = mapOf("brush.type" to brush.javaClass.name, COMPONENT_KEY to COMPONENT_NAME)
        )
    }

    private companion object {
        private const val COMPONENT_NAME = "BackgroundResolver"
        private const val COMPONENT_KEY = "component"
        private const val GRAPHICS_LAYER_NAME_FALLBACK = "graphicsLayer"
        private const val SHAPE_PROPERTY_NAME = "shape"
    }
}
