/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.ViewBoundsResolver
import fr.xgouchet.elmyr.Forge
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
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class NativeViewClipResolverTest {

    @Mock
    lateinit var mockViewBoundsResolver: ViewBoundsResolver

    @Mock
    lateinit var mockView: View

    @Mock
    lateinit var mockChildren: ViewGroup

    @Mock
    lateinit var mockClip: Rect

    private lateinit var testedResolver: NativeViewClipResolver

    private var fakeLocationX = 0
    private var fakeLocationY = 0
    private var fakeClipLeft = 0
    private var fakeClipTop = 0
    private var fakeClipRight = 0
    private var fakeClipBottom = 0
    private var fakePaddingLeft = 0
    private var fakePaddingTop = 0
    private var fakePaddingRight = 0
    private var fakePaddingBottom = 0
    private var fakeChildrenWidth = 0
    private var fakeChildrenHeight = 0
    private var fakeTranslationX = 0
    private var fakeTranslationY = 0
    private lateinit var fakePixels: GlobalBounds

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeLocationX = forge.anEvenInt(0, 400)
        fakeLocationY = forge.anEvenInt(0, 400)
        fakeClipLeft = forge.anEvenInt(0, 100)
        fakeClipTop = forge.anEvenInt(0, 100)
        fakeClipRight = fakeClipLeft + forge.anEvenInt(2, 200)
        fakeClipBottom = fakeClipTop + forge.anEvenInt(2, 200)
        fakePaddingLeft = forge.anEvenInt(2, 20)
        fakePaddingTop = forge.anEvenInt(2, 20)
        fakePaddingRight = forge.anEvenInt(2, 20)
        fakePaddingBottom = forge.anEvenInt(2, 20)
        fakeChildrenWidth = forge.anEvenInt(200, 600)
        fakeChildrenHeight = forge.anEvenInt(200, 600)
        fakeTranslationX = forge.anEvenInt(0, 400)
        fakeTranslationY = forge.anEvenInt(0, 400)
        fakePixels = GlobalBounds(
            x = forge.anEvenInt(0, 400).toLong(),
            y = forge.anEvenInt(0, 400).toLong(),
            width = forge.anEvenInt(200, 600).toLong(),
            height = forge.anEvenInt(200, 600).toLong()
        )
        mockClip.left = fakeClipLeft
        mockClip.top = fakeClipTop
        mockClip.right = fakeClipRight
        mockClip.bottom = fakeClipBottom
        whenever(mockClip.width()).thenReturn(fakeClipRight - fakeClipLeft)
        whenever(mockClip.height()).thenReturn(fakeClipBottom - fakeClipTop)
        doAnswer { invocation ->
            val location = invocation.getArgument<IntArray>(0)
            location[0] = fakeLocationX
            location[1] = fakeLocationY
            null
        }.whenever(mockView).getLocationOnScreen(any())
        whenever(mockChildren.width).thenReturn(fakeChildrenWidth)
        whenever(mockChildren.height).thenReturn(fakeChildrenHeight)
        testedResolver = NativeViewClipResolver(mockViewBoundsResolver)
    }

    @Test
    fun `M resolve no clip W resolve() { no clip bounds and no children }`() {
        // When
        val result = testedResolver.resolve(mockView, null, null, false, null, DENSITY)

        // Then
        assertThat(result).isEqualTo(NativeViewClips(null, null, null, null))
        verifyNoInteractions(mockViewBoundsResolver)
    }

    @Test
    fun `M clip to the on-screen bounds W resolve() { live view with clip bounds }`() {
        // Given
        whenever(mockView.clipBounds).thenReturn(mockClip)

        // When
        val result = testedResolver.resolve(mockView, null, null, false, null, DENSITY)

        // Then
        assertThat(result).isEqualTo(
            NativeViewClips(
                explicit = CapturedBounds(
                    (fakeLocationX + fakeClipLeft) / 2L,
                    (fakeLocationY + fakeClipTop) / 2L,
                    (fakeClipRight - fakeClipLeft) / 2L,
                    (fakeClipBottom - fakeClipTop) / 2L
                ),
                childPadding = null,
                pixel = null,
                pixelChildPadding = null
            )
        )
    }

    @Test
    fun `M keep the on-screen clip unscaled W resolve() { unknown density }`() {
        // Given
        whenever(mockView.clipBounds).thenReturn(mockClip)

        // When
        val result = testedResolver.resolve(mockView, null, null, false, null, 0f)

        // Then
        assertThat(result.explicit).isEqualTo(
            CapturedBounds(
                fakeLocationX + fakeClipLeft.toLong(),
                fakeLocationY + fakeClipTop.toLong(),
                (fakeClipRight - fakeClipLeft).toLong(),
                (fakeClipBottom - fakeClipTop).toLong()
            )
        )
    }

    @Test
    fun `M clip children to the padded bounds W resolve() { live group clips to padding }`(forge: Forge) {
        // Given
        stubPaddedChildren(clipToPadding = true)
        val fakePaddedBounds = GlobalBounds(
            forge.aLong(0, 400),
            forge.aLong(0, 400),
            forge.aLong(1, 400),
            forge.aLong(1, 400)
        )
        whenever(mockViewBoundsResolver.resolveViewPaddedBounds(mockChildren, DENSITY))
            .thenReturn(fakePaddedBounds)

        // When
        val result = testedResolver.resolve(mockView, null, null, false, mockChildren, DENSITY)

        // Then
        assertThat(result).isEqualTo(
            NativeViewClips(
                explicit = null,
                childPadding = CapturedBounds(
                    fakePaddedBounds.x,
                    fakePaddedBounds.y,
                    fakePaddedBounds.width,
                    fakePaddedBounds.height
                ),
                pixel = null,
                pixelChildPadding = null
            )
        )
    }

    @Test
    fun `M not clip children W resolve() { group does not clip to padding }`() {
        // Given
        stubPaddedChildren(clipToPadding = false)

        // When
        val result = testedResolver.resolve(mockView, null, null, false, mockChildren, DENSITY)

        // Then
        assertThat(result.childPadding).isNull()
        verifyNoInteractions(mockViewBoundsResolver)
    }

    @Test
    fun `M not clip children W resolve() { group has no padding }`() {
        // Given
        whenever(mockChildren.clipToPadding).thenReturn(true)

        // When
        val result = testedResolver.resolve(mockView, null, null, false, mockChildren, DENSITY)

        // Then
        assertThat(result.childPadding).isNull()
        verifyNoInteractions(mockViewBoundsResolver)
    }

    @Test
    fun `M derive every clip from the pixels W resolve() { measured view with clip and padded children }`() {
        // Given
        whenever(mockView.clipBounds).thenReturn(mockClip)
        stubPaddedChildren(clipToPadding = true)
        val expectedPixelClip = GlobalBounds(
            fakePixels.x + fakeClipLeft,
            fakePixels.y + fakeClipTop,
            (fakeClipRight - fakeClipLeft).toLong(),
            (fakeClipBottom - fakeClipTop).toLong()
        )
        val expectedPixelPadding = GlobalBounds(
            fakePixels.x + fakePaddingLeft,
            fakePixels.y + fakePaddingTop,
            fakePixels.width - fakePaddingLeft - fakePaddingRight,
            fakePixels.height - fakePaddingTop - fakePaddingBottom
        )

        // When
        val result = testedResolver.resolve(mockView, fakePixels, null, false, mockChildren, DENSITY)

        // Then
        assertThat(result).isEqualTo(
            NativeViewClips(
                explicit = expectedPixelClip.halved(),
                childPadding = expectedPixelPadding.halved(),
                pixel = expectedPixelClip,
                pixelChildPadding = expectedPixelPadding
            )
        )
        verifyNoInteractions(mockViewBoundsResolver)
    }

    @Test
    fun `M project the local clips through the transform W resolve() { transformed view }`() {
        // Given
        val stubTransform = ViewTransform(
            floatArrayOf(1f, 0f, fakeTranslationX.toFloat(), 0f, 1f, fakeTranslationY.toFloat(), 0f, 0f, 1f),
            fakePixels
        )
        whenever(mockView.clipBounds).thenReturn(mockClip)
        stubPaddedChildren(clipToPadding = true)
        val expectedPixelClip = GlobalBounds(
            fakeTranslationX + fakeClipLeft.toLong(),
            fakeTranslationY + fakeClipTop.toLong(),
            (fakeClipRight - fakeClipLeft).toLong(),
            (fakeClipBottom - fakeClipTop).toLong()
        )
        val expectedPixelPadding = GlobalBounds(
            fakeTranslationX + fakePaddingLeft.toLong(),
            fakeTranslationY + fakePaddingTop.toLong(),
            (fakeChildrenWidth - fakePaddingLeft - fakePaddingRight).toLong(),
            (fakeChildrenHeight - fakePaddingTop - fakePaddingBottom).toLong()
        )

        // When
        val result = testedResolver.resolve(mockView, fakePixels, stubTransform, false, mockChildren, DENSITY)

        // Then
        assertThat(result).isEqualTo(
            NativeViewClips(
                explicit = expectedPixelClip.halved(),
                childPadding = expectedPixelPadding.halved(),
                pixel = expectedPixelClip,
                pixelChildPadding = expectedPixelPadding
            )
        )
    }

    @Test
    fun `M round the clip outwards and keep the children padding W resolve() { rasterized view }`() {
        // Given
        val stubTransform = ViewTransform(
            floatArrayOf(1f, 0f, fakeTranslationX + 1f, 0f, 1f, fakeTranslationY + 1f, 0f, 0f, 1f),
            fakePixels
        )
        whenever(mockView.clipBounds).thenReturn(mockClip)
        stubPaddedChildren(clipToPadding = true)
        val expectedPixelClip = GlobalBounds(
            fakeTranslationX + 1L + fakeClipLeft,
            fakeTranslationY + 1L + fakeClipTop,
            (fakeClipRight - fakeClipLeft).toLong(),
            (fakeClipBottom - fakeClipTop).toLong()
        )
        val expectedPixelPadding = GlobalBounds(
            fakeTranslationX + 1L + fakePaddingLeft,
            fakeTranslationY + 1L + fakePaddingTop,
            (fakeChildrenWidth - fakePaddingLeft - fakePaddingRight).toLong(),
            (fakeChildrenHeight - fakePaddingTop - fakePaddingBottom).toLong()
        )

        // When
        val result = testedResolver.resolve(mockView, fakePixels, stubTransform, true, mockChildren, DENSITY)

        // Then
        assertThat(result).isEqualTo(
            NativeViewClips(
                explicit = CapturedBounds(
                    expectedPixelClip.x / 2,
                    expectedPixelClip.y / 2,
                    expectedPixelClip.width / 2 + 1,
                    expectedPixelClip.height / 2 + 1
                ),
                childPadding = expectedPixelPadding.toNormalizedBounds(DENSITY),
                pixel = expectedPixelClip,
                pixelChildPadding = expectedPixelPadding
            )
        )
    }

    private fun stubPaddedChildren(clipToPadding: Boolean) {
        whenever(mockChildren.clipToPadding).thenReturn(clipToPadding)
        whenever(mockChildren.paddingLeft).thenReturn(fakePaddingLeft)
        whenever(mockChildren.paddingTop).thenReturn(fakePaddingTop)
        whenever(mockChildren.paddingRight).thenReturn(fakePaddingRight)
        whenever(mockChildren.paddingBottom).thenReturn(fakePaddingBottom)
    }

    private fun GlobalBounds.halved() = CapturedBounds(x / 2, y / 2, width / 2, height / 2)

    private fun Forge.anEvenInt(min: Int, max: Int): Int = anInt(min / 2, max / 2) * 2

    private companion object {
        const val DENSITY = 2f
    }
}
