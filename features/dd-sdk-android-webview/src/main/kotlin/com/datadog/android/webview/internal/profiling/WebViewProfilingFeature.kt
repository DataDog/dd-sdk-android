/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import android.content.Context
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.net.RequestFactory
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.FeatureStorageConfiguration
import com.datadog.android.api.storage.NoOpDataWriter
import java.util.concurrent.atomic.AtomicBoolean

internal class WebViewProfilingFeature(
    override val requestFactory: RequestFactory
) : StorageBackedFeature {

    internal var dataWriter: DataWriter<WebViewProfileEvent> = NoOpDataWriter()
    internal val initialized = AtomicBoolean(false)

    // region Feature

    override val name: String = WEB_PROFILING_FEATURE_NAME

    override val storageConfiguration: FeatureStorageConfiguration = STORAGE_CONFIGURATION

    override fun onInitialize(appContext: Context) {
        dataWriter = WebViewProfilingDataWriter()
        initialized.set(true)
    }

    override fun onStop() {
        dataWriter = NoOpDataWriter()
        initialized.set(false)
    }

    // endregion

    companion object {
        internal const val WEB_PROFILING_FEATURE_NAME = "web-profiling"
        private const val MAX_ITEM_SIZE_BYTES = 10L * 1024 * 1024
        private const val MAX_BATCH_SIZE_BYTES = 10L * 1024 * 1024
        private const val MAX_ITEMS_PER_BATCH = 1

        internal val STORAGE_CONFIGURATION: FeatureStorageConfiguration =
            FeatureStorageConfiguration.DEFAULT.copy(
                maxItemSize = MAX_ITEM_SIZE_BYTES,
                maxBatchSize = MAX_BATCH_SIZE_BYTES,
                maxItemsPerBatch = MAX_ITEMS_PER_BATCH
            )
    }
}
