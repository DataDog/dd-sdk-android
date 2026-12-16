/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.domain.scope

import com.datadog.android.internal.attributes.ViewScopeInstrumentationType

internal data class RumViewInfo(
    val key: RumScopeKey,
    val attributes: Map<String, Any?>,
    val instrumentationType: ViewScopeInstrumentationType?,
    val isActive: Boolean
)

internal interface RumViewChangedListener {
    fun onViewChanged(viewInfo: RumViewInfo)
}
