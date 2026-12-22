/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class TileInferenceTest {

    private val testedResource = FakeResource()

    @Test
    fun `M close the resource and rethrow W closeOnFailure() {the block throws}`() {
        // Given
        val fakeError = IllegalStateException()

        // When
        val thrown = assertThrows<IllegalStateException> {
            testedResource.closeOnFailure<FakeResource, Unit> { throw fakeError }
        }

        // Then
        assertThat(thrown).isSameAs(fakeError)
        assertThat(testedResource.closed).isEqualTo(1)
    }

    @Test
    fun `M keep the resource open and return the result W closeOnFailure() {the block returns}`() {
        // When
        val result = testedResource.closeOnFailure { it.hashCode() }

        // Then
        assertThat(result).isEqualTo(testedResource.hashCode())
        assertThat(testedResource.closed).isEqualTo(0)
    }

    private class FakeResource : AutoCloseable {
        var closed = 0

        override fun close() {
            closed++
        }
    }
}
