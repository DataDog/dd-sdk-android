/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.domain.accessibility

import android.content.Context
import android.provider.Settings
import com.datadog.android.api.InternalLogger

internal class GlobalWrapper {
    internal fun getFloat(
        internalLogger: InternalLogger,
        applicationContext: Context,
        key: String
    ): Float? {
        return try {
            val value = Settings.Global.getFloat(
                applicationContext.contentResolver,
                key,
                Float.NaN
            )
            if (value.isNaN()) null else value
        } catch (e: SecurityException) {
            internalLogger.log(
                level = InternalLogger.Level.ERROR,
                target = InternalLogger.Target.MAINTAINER,
                messageBuilder = { "Security exception accessing $key" },
                throwable = e
            )
            null
        }
    }
}
