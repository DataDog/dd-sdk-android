/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.view.View
import android.view.ViewGroup
import androidx.annotation.UiThread
import com.datadog.android.api.InternalLogger
import java.util.Locale

/**
 * First-match-wins lookup, mirroring the legacy `TreeViewTraversal.findMapperForView` registry.
 * Falls back to [fallbackMapper] for any view with no dedicated mapper, logging telemetry once per
 * unmapped framework view type so unsupported views are visible without spamming logs every frame.
 * Application view classes are not reported: no mapper can be added for them, and each class name
 * would otherwise become a distinct telemetry message.
 */
internal class CapturedViewMapperRegistry(
    private val mappers: List<CapturedMapperTypeWrapper<*>>,
    private val fallbackMapper: CapturedViewMapper<View>,
    private val internalLogger: InternalLogger
) {
    private val reportedViewTypes = mutableSetOf<String>()

    @UiThread
    fun resolve(view: View): CapturedViewMapper<View> {
        val mapper = mappers.firstOrNull { it.supportsView(view) }?.getUnsafeMapper()
        if (mapper != null) return mapper

        if (view !is ViewGroup) {
            reportUnmappedViewType(view)
        }
        return fallbackMapper
    }

    @UiThread
    private fun reportUnmappedViewType(view: View) {
        val viewType = view.javaClass.canonicalName ?: view.javaClass.name

        @Suppress("UnsafeThirdPartyFunctionCall") // Prefix checks over an owned, non-null list.
        val isFrameworkView = FRAMEWORK_PACKAGE_PREFIXES.any { viewType.startsWith(it) }
        if (!isFrameworkView) return
        // Deduplicate before constructing telemetry properties or its message builder.
        if (!reportedViewTypes.add(viewType)) return
        internalLogger.log(
            level = InternalLogger.Level.INFO,
            target = InternalLogger.Target.TELEMETRY,
            messageBuilder = { UNMAPPED_VIEW_MESSAGE.format(Locale.US, viewType) },
            throwable = null,
            onlyOnce = true,
            additionalProperties = mapOf("replay.widget.type" to viewType)
        )
    }

    private companion object {
        const val UNMAPPED_VIEW_MESSAGE = "No mapper found for view %s"
        val FRAMEWORK_PACKAGE_PREFIXES = listOf("android.", "androidx.", "com.google.android.")
    }
}
