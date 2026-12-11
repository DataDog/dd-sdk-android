/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.data

import androidx.annotation.AnyThread

/**
 * A feature that keeps a copy of its stored data in memory, such as a cache that it persists. The SDK core calls
 * [clearAllData] when the application clears all data, before it deletes the stored data, so that the feature cannot
 * write its copy back. It matches the `DataClearable` protocol of the iOS SDK.
 */
interface DataClearable {

    /** Drops the data that the feature keeps in memory. */
    @AnyThread
    fun clearAllData()
}
