/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.api.feature

import com.datadog.android.core.configuration.BatchSize
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.core.configuration.UploadFrequency
import com.datadog.android.core.configuration.UploadSchedulerStrategy

/**
 * Optional interface for a [StorageBackedFeature] that batches and uploads its data with values
 * other than the SDK-wide ones set with [Configuration.Builder.setBatchSize] and
 * [Configuration.Builder.setUploadFrequency]. Both values are read before [Feature.onInitialize].
 */
interface UploadTimingOverride {

    /**
     * The batch size to use for this feature.
     */
    val batchSize: BatchSize

    /**
     * The upload frequency to use for this feature. An [UploadSchedulerStrategy] set with
     * [Configuration.Builder.setUploadSchedulerStrategy] still takes precedence.
     */
    val uploadFrequency: UploadFrequency
}
