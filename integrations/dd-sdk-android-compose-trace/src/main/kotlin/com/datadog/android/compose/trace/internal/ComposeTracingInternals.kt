/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace.internal

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import com.datadog.android.internal.compose.ComposeTag

internal val LocalDatadogFirstRender = staticCompositionLocalOf<FirstRenderController?> { null }

internal val DatadogComposeTagPropertyKey: SemanticsPropertyKey<String> = SemanticsPropertyKey(
    name = ComposeTag.SEMANTICS_PROPERTY_NAME
)

internal fun Modifier.datadogComposeTagSemantics(tag: String): Modifier {
    return semantics {
        this[DatadogComposeTagPropertyKey] = tag
    }
}
