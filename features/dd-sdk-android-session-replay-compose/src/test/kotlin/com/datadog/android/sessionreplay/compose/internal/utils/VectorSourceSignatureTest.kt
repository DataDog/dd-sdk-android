/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.graphics.Bitmap
import com.datadog.android.internal.system.BuildSdkVersionProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.nio.ByteBuffer

internal class VectorSourceSignatureTest {
    private val stubSdkVersion: BuildSdkVersionProvider = mock {
        on { isAtLeastO } doReturn true
    }
    private val testedSignature = VectorSourceSignature(stubSdkVersion)

    @Test
    fun `M fingerprint pixel bytes W of()`() {
        // Given
        val stubFirst = bitmap(byteArrayOf(1, 2, 3, 4))
        val stubSame = bitmap(byteArrayOf(1, 2, 3, 4))
        val stubOther = bitmap(byteArrayOf(1, 2, 3, 5))

        // When
        val fakeSignatures = listOf(stubFirst, stubSame, stubOther).map(testedSignature::of)

        // Then
        assertThat(fakeSignatures[0]).isNotNull()
        assertThat(fakeSignatures[1]).isEqualTo(fakeSignatures[0])
        assertThat(fakeSignatures[2]).isNotEqualTo(fakeSignatures[0])
    }

    @Test
    fun `M hash only the current image W of() { smaller image after a larger one }`() {
        // Given
        val stubLarge = bitmap(byteArrayOf(9, 9, 9, 9, 9, 9, 9, 9))
        val stubSmall = bitmap(byteArrayOf(1, 2, 3, 4))
        testedSignature.of(stubLarge)

        // When
        val fakeReused = testedSignature.of(stubSmall)

        // Then
        assertThat(fakeReused).isEqualTo(VectorSourceSignature(stubSdkVersion).of(bitmap(byteArrayOf(1, 2, 3, 4))))
    }

    @ParameterizedTest
    @ValueSource(strings = ["recycled", "hardware", "empty", "oversized"])
    fun `M skip images it cannot read cheaply W of()`(fakeCase: String) {
        // Given
        val stubBitmap = bitmap(byteArrayOf(1, 2, 3, 4))
        when (fakeCase) {
            "recycled" -> whenever(stubBitmap.isRecycled).thenReturn(true)
            "hardware" -> whenever(stubBitmap.config).thenReturn(Bitmap.Config.HARDWARE)
            "empty" -> whenever(stubBitmap.byteCount).thenReturn(0)
            "oversized" -> whenever(stubBitmap.byteCount).thenReturn(256 * 256 * 4 + 1)
        }

        // When
        val fakeSignature = testedSignature.of(stubBitmap)

        // Then
        assertThat(fakeSignature).isNull()
        verify(stubBitmap, never()).copyPixelsToBuffer(any())
    }

    private fun bitmap(pixels: ByteArray): Bitmap = mock<Bitmap>().also {
        whenever(it.config).thenReturn(Bitmap.Config.ARGB_8888)
        whenever(it.byteCount).thenReturn(pixels.size)
        whenever(it.copyPixelsToBuffer(any())).thenAnswer { invocation ->
            invocation.getArgument<ByteBuffer>(0).put(pixels)
            null
        }
    }
}
