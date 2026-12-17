/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection

import com.datadog.android.sessionreplay.textdetection.internal.UnboundDbTextDetector
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class TextDetectionExtensionSupportTest {

    @Test
    fun `M supply a detector W getTextDetector()`() {
        // Given
        val testedSupport = TextDetectionExtensionSupport()

        // When
        val result = testedSupport.getTextDetector()

        // Then
        assertThat(result).isInstanceOf(UnboundDbTextDetector::class.java)
    }
}
