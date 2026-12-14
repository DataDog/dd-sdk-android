/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.tracking

import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import com.datadog.android.api.SdkCore
import com.datadog.android.rum.internal.RumFeature

internal fun RumFeature.startDialogFragmentGesturesTracking(fragment: Fragment, sdkCore: SdkCore) {
    val context = fragment.context ?: return
    if (fragment !is DialogFragment) return

    actionTrackingStrategy.getGesturesTracker()
        .startTracking(fragment.dialog?.window, context, sdkCore)
}
