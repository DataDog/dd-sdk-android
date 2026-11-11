/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.ModifierInfo
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection
import com.datadog.android.sessionreplay.compose.internal.reflection.getSafe
import java.lang.reflect.InvocationTargetException

/**
 * Reads only the inner text layout's coordinates; no editable text or selection is reflected. The
 * reflective lookups are resolved once; unknown runtimes keep the semantic fallback.
 */
@Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall") // Optional internals; failures keep the fallback.
internal fun editableTextCoordinates(
    modifiers: List<ModifierInfo>,
    internalLogger: InternalLogger
): LayoutCoordinates? {
    val modifierClass = ComposeReflection.CoreTextFieldSemanticsModifierClass ?: return null
    val modifier = modifiers.firstOrNull { modifierClass.isInstance(it.modifier) }?.modifier ?: return null
    val state = ComposeReflection.StateFieldOfCoreTextFieldSemanticsModifier?.getSafe(modifier) ?: return null
    val getter = ComposeReflection.LayoutCoordinatesMethodOfTextFieldState ?: return null
    return try {
        (getter.invoke(state) as? LayoutCoordinates)?.takeIf { it.isAttached }
    } catch (e: ReflectiveOperationException) {
        logEditableLayoutFailure(internalLogger, e)
        null
    } catch (e: IllegalArgumentException) {
        logEditableLayoutFailure(internalLogger, e)
        null
    }
}

private fun logEditableLayoutFailure(internalLogger: InternalLogger, error: Exception) {
    val cause = (error as? InvocationTargetException)?.targetException ?: error
    internalLogger.log(
        InternalLogger.Level.WARN,
        InternalLogger.Target.TELEMETRY,
        { "Unable to read editable text layout coordinates" },
        cause,
        onlyOnce = true
    )
}
