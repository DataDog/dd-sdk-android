/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import android.content.Context
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.net.RequestFactory
import com.datadog.android.api.storage.FeatureStorageConfiguration
import com.datadog.android.api.storage.NoOpDataWriter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class WebViewProfilingFeatureTest {

    private lateinit var testedFeature: WebViewProfilingFeature

    @Mock
    lateinit var mockRequestFactory: RequestFactory

    @Mock
    lateinit var mockAppContext: Context

    @BeforeEach
    fun `set up`() {
        testedFeature = WebViewProfilingFeature(mockRequestFactory)
    }

    @Test
    fun `M provide feature name W name`() {
        // When / Then
        assertThat(testedFeature.name)
            .isEqualTo(Feature.WEB_PROFILING_FEATURE_NAME)
    }

    @Test
    fun `M provide single-item default storage configuration W storageConfiguration`() {
        // When / Then
        assertThat(testedFeature.storageConfiguration)
            .isEqualTo(WebViewProfilingFeature.STORAGE_CONFIGURATION)
        assertThat(testedFeature.storageConfiguration.maxItemSize)
            .isEqualTo(FeatureStorageConfiguration.DEFAULT.maxItemSize)
        assertThat(testedFeature.storageConfiguration.maxBatchSize)
            .isEqualTo(FeatureStorageConfiguration.DEFAULT.maxBatchSize)
        assertThat(testedFeature.storageConfiguration.maxItemsPerBatch)
            .isEqualTo(1)
    }

    @Test
    fun `M initialize dataWriter W onInitialize()`() {
        // When
        testedFeature.onInitialize(mockAppContext)

        // Then
        assertThat(testedFeature.dataWriter)
            .isInstanceOf(WebViewProfilingDataWriter::class.java)
        assertThat(testedFeature.initialized.get()).isTrue()
    }

    @Test
    fun `M reset dataWriter W onStop()`() {
        // Given
        testedFeature.onInitialize(mockAppContext)

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.initialized.get()).isFalse()
        assertThat(testedFeature.dataWriter)
            .isInstanceOf(NoOpDataWriter::class.java)
    }
}
