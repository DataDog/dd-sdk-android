/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import example.fixtures.builder.PublicConstructorRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class CrossModuleConstructorTest {
    @Test
    fun `M construct public models across modules W PublicConstructorRecord() and Details()`() {
        // When
        val details = PublicConstructorRecord.Details(42)
        val result = PublicConstructorRecord("other module", details)

        // Then
        assertThat(result.name).isEqualTo("other module")
        assertThat(result.details).isSameAs(details)
        assertThat(result.details.count).isEqualTo(42)
    }
}
