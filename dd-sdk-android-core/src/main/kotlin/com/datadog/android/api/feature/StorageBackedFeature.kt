/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.api.feature

import com.datadog.android.api.net.RequestFactory
import com.datadog.android.api.storage.FeatureStorageConfiguration
import com.datadog.android.core.configuration.BatchSize
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.core.configuration.UploadFrequency
import com.datadog.android.core.configuration.UploadSchedulerStrategy

/**
 * Interface to be implemented by the feature, which requires storage, to be
 * registered with [SdkCore].
 */
interface StorageBackedFeature : Feature {

    /**
     * Provides an instance of [RequestFactory] for the given feature. Will be
     * called before [Feature.onInitialize].
     */
    val requestFactory: RequestFactory

    /**
     * Provides storage configuration for the given feature. Will be
     * called before [Feature.onInitialize].
     */
    val storageConfiguration: FeatureStorageConfiguration

    /**
     * Provides the batch size to use for this feature instead of the one set with
     * [Configuration.Builder.setBatchSize]. Returns null to use the SDK-wide value. Will be
     * called before [Feature.onInitialize].
     */
    val batchSize: BatchSize?
        get() = null

    /**
     * Provides the upload frequency to use for this feature instead of the one set with
     * [Configuration.Builder.setUploadFrequency]. Returns null to use the SDK-wide value. An
     * [UploadSchedulerStrategy] set with [Configuration.Builder.setUploadSchedulerStrategy]
     * still takes precedence. Will be called before [Feature.onInitialize].
     */
    val uploadFrequency: UploadFrequency?
        get() = null
}
