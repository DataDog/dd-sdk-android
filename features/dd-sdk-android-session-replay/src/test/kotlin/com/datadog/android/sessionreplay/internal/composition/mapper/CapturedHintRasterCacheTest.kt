/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.graphics.Bitmap
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.CaptureWorkToken
import com.datadog.android.sessionreplay.internal.composition.DefaultCapturedIdentityFactory
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CapturedHintRasterCacheTest {
    @Mock lateinit var mockBitmap: Bitmap

    @Mock lateinit var mockOtherBitmap: Bitmap

    @Mock lateinit var mockToken: CaptureWorkToken
    private lateinit var fakeIdentities: DefaultCapturedIdentityFactory

    @BeforeEach
    fun setUp(@StringForgery fakeScope: String) {
        fakeIdentities = DefaultCapturedIdentityFactory(RumViewIdentityScope(fakeScope))
        whenever(mockToken.isValid()).thenReturn(true)
        whenever(mockBitmap.allocationByteCount).thenReturn(16)
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(16)
    }

    @Test
    fun `M reuse pixels W resolve() { unchanged inputs }`(@StringForgery fakeKey: String) {
        // Given
        val testedCache = CapturedHintRasterCache()
        val fakeOwner = owner(0)
        var renders = 0

        // When
        val first = testedCache.resolve(fakeOwner, fakeKey, 0L, mockToken) {
            renders++
            mockBitmap
        }
        val second = testedCache.resolve(fakeOwner, fakeKey, 0L, mockToken) {
            renders++
            mockOtherBitmap
        }

        // Then
        assertThat(first).isSameAs(mockBitmap)
        assertThat(second).isSameAs(first)
        assertThat(renders).isEqualTo(1)
    }

    @Test
    fun `M invalidate owner inputs and RUM scope W resolve()`(@StringForgery fakeKey: String) {
        // Given
        val testedCache = CapturedHintRasterCache()
        val fakeOwner = owner(0)
        testedCache.resolve(fakeOwner, fakeKey, 0L, mockToken) { mockBitmap }
        val fakeOtherScope = DefaultCapturedIdentityFactory(RumViewIdentityScope(fakeOwner.scope.value + "-next"))
        val fakeOtherOwner = fakeOtherScope.view(fakeOtherScope.window("window"), "0")
        var renders = 0

        // When
        val changed = testedCache.resolve(fakeOwner, fakeKey + "-changed", 0L, mockToken) {
            renders++
            mockOtherBitmap
        }
        val scoped = testedCache.resolve(fakeOtherOwner, fakeKey + "-changed", 0L, mockToken) {
            renders++
            mockBitmap
        }

        // Then
        assertThat(changed).isSameAs(mockOtherBitmap)
        assertThat(scoped).isSameAs(mockBitmap)
        assertThat(renders).isEqualTo(2)
    }

    @Test
    fun `M retain a useful working set W resolve() { repeated fixed-order N plus one owners }`() {
        // Given
        val testedCache = CapturedHintRasterCache(maxBytes = 64, maxEntries = 2)
        val fakeOwners = (0..2).map { owner(it) }
        val renders = IntArray(3)

        // When
        repeat(5) {
            fakeOwners.forEachIndexed { index, identity ->
                testedCache.resolve(identity, index, 0L, mockToken) {
                    renders[index]++
                    mockBitmap
                }
            }
        }

        // Then
        assertThat(renders).containsExactly(1, 1, 5)
    }

    @Test
    fun `M replace inactive owners W resolve() { working set changes }`() {
        // Given
        val testedCache = CapturedHintRasterCache(maxBytes = 64, maxEntries = 2)
        repeat(2) { index -> testedCache.resolve(owner(index), index, 0L, mockToken) { mockBitmap } }
        var renders = 0

        // When
        repeat(5) {
            for (index in 2..3) {
                testedCache.resolve(owner(index), index, 0L, mockToken) {
                    renders++
                    mockOtherBitmap
                }
            }
        }

        // Then
        assertThat(renders).isLessThan(10)
        assertThat(renders).isEqualTo(3)
    }

    @Test
    fun `M preserve reusable entries W resolve() { bitmap plus key exceeds byte budget }`() {
        // Given
        val testedCache = CapturedHintRasterCache(maxBytes = 20)
        testedCache.resolve(owner(0), 0, 0L, mockToken) { mockBitmap }
        var oversizedRenders = 0
        var cachedRenders = 0

        // When
        repeat(3) {
            testedCache.resolve(owner(1), 1, 5L, mockToken) {
                oversizedRenders++
                mockOtherBitmap
            }
            testedCache.resolve(owner(0), 0, 0L, mockToken) {
                cachedRenders++
                mockOtherBitmap
            }
        }

        // Then
        assertThat(oversizedRenders).isEqualTo(3)
        assertThat(cachedRenders).isZero()
    }

    @Test
    fun `M skip expired work and retry fresh work W resolve()`(@StringForgery fakeKey: String) {
        // Given
        val testedCache = CapturedHintRasterCache()
        val fakeOwner = owner(0)
        var renders = 0
        whenever(mockToken.isValid()).thenReturn(false)

        // When
        val expired = testedCache.resolve(fakeOwner, fakeKey, 0L, mockToken) {
            renders++
            mockBitmap
        }
        whenever(mockToken.isValid()).thenReturn(true)
        val expiresDuringRender = testedCache.resolve(fakeOwner, fakeKey, 0L, mockToken) {
            renders++
            whenever(mockToken.isValid()).thenReturn(false)
            mockBitmap
        }
        whenever(mockToken.isValid()).thenReturn(true)
        val fresh = testedCache.resolve(fakeOwner, fakeKey, 0L, mockToken) {
            renders++
            mockOtherBitmap
        }
        val reused = testedCache.resolve(fakeOwner, fakeKey, 0L, mockToken) {
            renders++
            mockBitmap
        }

        // Then
        assertThat(expired).isNull()
        assertThat(expiresDuringRender).isNull()
        assertThat(fresh).isSameAs(mockOtherBitmap)
        assertThat(reused).isSameAs(fresh)
        assertThat(renders).isEqualTo(2)
    }

    @Test
    fun `M retry failed rendering W resolve()`(@StringForgery fakeKey: String) {
        // Given
        val testedCache = CapturedHintRasterCache()
        val fakeOwner = owner(0)

        // When
        val failed = testedCache.resolve(fakeOwner, fakeKey, 0L, mockToken) { null }
        val fresh = testedCache.resolve(fakeOwner, fakeKey, 0L, mockToken) { mockBitmap }

        // Then
        assertThat(failed).isNull()
        assertThat(fresh).isSameAs(mockBitmap)
    }

    private fun owner(index: Int): CapturedIdentity = fakeIdentities.view(fakeIdentities.window("window"), "$index")
}
