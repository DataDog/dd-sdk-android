/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress("INVISIBLE_REFERENCE")

package com.datadog.android.compose.internal.utils

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.LayoutNode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.compose.DatadogSemanticsPropertyKey
import com.datadog.android.rum.RumAttributes.ACTION_TARGET_ROLE
import com.datadog.android.rum.RumAttributes.ACTION_TARGET_SELECTED
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

internal class LayoutNodeUtils {

    internal var useDirectAccessor = true
    internal var outerCoordinatorGetter: Method? = null

    @Suppress("CyclomaticComplexMethod")
    fun resolveLayoutNode(node: LayoutInfo): TargetNode? {
        return runSafe("resolveLayoutNode") {
            var isClickable = false
            var isScrollable = false
            var datadogTag: String? = null
            var role: Role? = null
            var selected: Boolean? = null
            val customAttributes = mutableMapOf<String, Any?>()
            for (info in node.getModifierInfo()) {
                val modifier = info.modifier
                if (modifier is SemanticsModifier) {
                    with(modifier.semanticsConfiguration) {
                        if (contains(SemanticsActions.OnClick)) {
                            isClickable = true
                        }
                        if (contains(SemanticsActions.ScrollBy)) {
                            isScrollable = true
                        }
                        getOrNull(DatadogSemanticsPropertyKey)?.let {
                            datadogTag = it
                        }
                        selected = selected ?: getOrNull(SemanticsProperties.Selected)
                        role = role ?: getOrNull(SemanticsProperties.Role)
                    }
                } else {
                    when (val name = modifier::class.qualifiedName) {
                        CLASS_NAME_SELECTABLE_ELEMENT,
                        CLASS_NAME_CLICKABLE_ELEMENT,
                        CLASS_NAME_COMBINED_CLICKABLE_ELEMENT -> {
                            role = role ?: getRole(modifier, name)
                            isClickable = true
                        }

                        CLASS_NAME_TOGGLEABLE_ELEMENT,
                        CLASS_NAME_TRI_STATE_TOGGLEABLE_ELEMENT -> {
                            isClickable = true
                        }

                        CLASS_NAME_SCROLLING_LAYOUT_ELEMENT,
                        CLASS_NAME_SCROLLABLE_ELEMENT -> {
                            isScrollable = true
                        }
                    }
                }
            }
            selected?.let {
                customAttributes[ACTION_TARGET_SELECTED] = it
            }
            role?.let {
                customAttributes[ACTION_TARGET_ROLE] = it
            }
            datadogTag?.let {
                TargetNode(
                    tag = it,
                    isClickable = isClickable,
                    isScrollable = isScrollable,
                    customAttributes = customAttributes.toMap()
                )
            }
        }
    }

    @Suppress("UnsafeThirdPartyFunctionCall")
    private fun getRole(obj: Any, modifierClassName: String): Role? {
        return runSafe("getRole($modifierClassName)") {
            val roleField = obj::class.java.getDeclaredField("role")
            roleField.isAccessible = true
            roleField.get(obj) as? Role
        }
    }

    fun getLayoutNodeBoundsInWindow(node: LayoutNode): Rect? = runSafe("getLayoutNodeBoundsInWindow") {
        if (useDirectAccessor) {
            val coordinates: LayoutCoordinates? = try {
                node.outerCoordinator
            } catch (_: NoSuchMethodError) {
                // Cache the compatible getter to avoid repeated discovery on touch events.
                useDirectAccessor = false
                outerCoordinatorGetter = findOuterCoordinatorGetter(LayoutNode::class.java)
                null
            }
            if (coordinates != null) return@runSafe coordinates.boundsInWindow()
        }
        outerCoordinatorGetter?.let { getter ->
            val coordinates = runSafe("getOuterCoordinator[reflection]") {
                try {
                    getter.invoke(node) as? LayoutCoordinates
                } catch (e: InvocationTargetException) {
                    @Suppress("ThrowingInternalException") // Preserve the cause for runSafe's fatal-error handling.
                    throw e.targetException
                }
            }
            if (coordinates != null) return@runSafe coordinates.boundsInWindow()
            outerCoordinatorGetter = null
        }
        getLayoutNodeBoundsUsingCoordinates(node)
    }

    internal fun getLayoutNodeBoundsUsingCoordinates(node: LayoutInfo): Rect? = runSafe(
        "getLayoutNodeBoundsUsingCoordinates"
    ) {
        var coordinates = node.coordinates
        val parentLayoutCoordinates = coordinates.parentLayoutCoordinates
        var parentCoordinates = coordinates.parentCoordinates
        // Include this layout's modifiers without stepping into its parent layout.
        while (parentCoordinates != null && parentCoordinates !== parentLayoutCoordinates) {
            coordinates = parentCoordinates
            parentCoordinates = coordinates.parentCoordinates
        }
        coordinates.boundsInWindow()
    }

    internal fun findOuterCoordinatorGetter(klass: Class<*>): Method? = SUPPORTED_MANGLING_SUFFIXES
        .firstNotNullOfOrNull { suffix ->
            try {
                @Suppress("UnsafeThirdPartyFunctionCall") // Missing ABI variants are expected during discovery.
                klass.getMethod("getOuterCoordinator$suffix")
            } catch (_: NoSuchMethodException) {
                null
            }
        }

    private fun <T> runSafe(callSite: String, action: () -> T): T? {
        try {
            return action()
        } catch (e: VirtualMachineError) {
            @Suppress("ThrowingInternalException") // Fatal VM errors must propagate to the host.
            throw e
        } catch (@Suppress("Deprecation") e: ThreadDeath) {
            @Suppress("ThrowingInternalException") // Thread termination must propagate to the host.
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
            // We rely on visibility suppression to access internal field,
            // any runtime exception must be caught here.
            (Datadog.getInstance() as? FeatureSdkCore)?.internalLogger?.log(
                level = InternalLogger.Level.WARN,
                targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
                messageBuilder = { "LayoutNodeUtils execution failure in $callSite." },
                throwable = e,
                onlyOnce = true
            )
        }
        return null
    }

    data class TargetNode(
        val tag: String,
        val isScrollable: Boolean,
        val isClickable: Boolean,
        val customAttributes: Map<String, Any?> = mapOf()
    )

    companion object {
        private val SUPPORTED_MANGLING_SUFFIXES = listOf("", "\$ui_release", "\$ui", "\$androidx_compose_ui_ui")

        private const val CLASS_NAME_CLICKABLE_ELEMENT =
            "androidx.compose.foundation.ClickableElement"
        private const val CLASS_NAME_COMBINED_CLICKABLE_ELEMENT =
            "androidx.compose.foundation.CombinedClickableElement"
        private const val CLASS_NAME_TOGGLEABLE_ELEMENT =
            "androidx.compose.foundation.selection.ToggleableElement"
        private const val CLASS_NAME_TRI_STATE_TOGGLEABLE_ELEMENT =
            "androidx.compose.foundation.selection.TriStateToggleableElement"
        private const val CLASS_NAME_SCROLLING_LAYOUT_ELEMENT =
            "androidx.compose.foundation.ScrollingLayoutElement"
        private const val CLASS_NAME_SCROLLABLE_ELEMENT =
            "androidx.compose.foundation.gestures.ScrollableElement"
        private const val CLASS_NAME_SELECTABLE_ELEMENT =
            "androidx.compose.foundation.selection.SelectableElement"
    }
}
