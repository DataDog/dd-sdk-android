/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection

import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.textdetection.internal.UnboundDbTextDetector
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class TextDetectionExtensionSupportTest {

    @Mock
    lateinit var mockBuildSdkVersionProvider: BuildSdkVersionProvider

    @Test
    fun `M supply a detector W getTextDetector() {API 24 or higher}`() {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastN) doReturn true
        val testedSupport = TextDetectionExtensionSupport(mockBuildSdkVersionProvider)

        // When
        val result = testedSupport.getTextDetector()

        // Then
        assertThat(result).isInstanceOf(UnboundDbTextDetector::class.java)
    }

    @Test
    fun `M supply no detector W getTextDetector() {below API 24}`() {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastN) doReturn false
        val testedSupport = TextDetectionExtensionSupport(mockBuildSdkVersionProvider)

        // When
        val result = testedSupport.getTextDetector()

        // Then
        assertThat(result).isNull()
    }
}
