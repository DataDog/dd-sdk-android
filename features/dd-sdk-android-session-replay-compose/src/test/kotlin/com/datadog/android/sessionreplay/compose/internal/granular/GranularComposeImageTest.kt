/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Bitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.Density
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.compose.internal.data.BitmapInfo
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class GranularComposeImageTest : GranularComposeTestFixture() {

    @Test
    fun `M crop source images without resizing W decompose() { image scrolls outside viewport }`() {
        // Given
        val fakeLayoutBounds = GlobalBounds(0, 0, 160, 160)
        val stubImage = imageNode(bitmap(100, 100), bounds = fakeLayoutBounds)

        // When
        val fakeImages = listOf(fakeLayoutBounds, GlobalBounds(0, 60, 160, 100), fakeLayoutBounds).map { visible ->
            whenever(mockSemanticsUtils.resolveVisibleBounds(eq(stubImage), any())).thenReturn(visible)
            checkNotNull(testedDecomposer.decompose(mockHost, request())).wireframes.single()
        }

        // Then
        assertThat(fakeImages).allMatch { it is CapturedWireframe.Pixel }
        assertThat(fakeImages.map { it.bounds }).containsOnly(CapturedBounds(0, 0, 160, 160))
        assertThat(fakeImages.map { it.clip?.top }).containsExactly(null, 60L, null)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M preserve image padding W decompose() { outer semantics and partial clipping }`(fakeMasked: Boolean) {
        // Given
        val stubImage = imageNode(bitmap(100, 100), bounds = GlobalBounds(0, 0, 224, 224))
        whenever(mockSemanticsUtils.resolvePainterBounds(eq(stubImage), any(), any()))
            .thenReturn(GlobalBounds(32, 32, 160, 160))
        whenever(mockSemanticsUtils.resolveVisibleBounds(eq(stubImage), any()))
            .thenReturn(GlobalBounds(0, 64, 224, 160))
        val fakeImagePrivacy = if (fakeMasked) ImagePrivacy.MASK_ALL else ImagePrivacy.MASK_NONE

        // When
        val result = checkNotNull(testedDecomposer.decompose(mockHost, request(imagePrivacy = fakeImagePrivacy)))

        // Then
        val image = result.wireframes.single()
        assertThat(image.bounds).isEqualTo(CapturedBounds(32, 32, 160, 160))
        assertThat(image.clip?.top).isEqualTo(32L)
        assertThat(image.clip?.left).isNull()
        assertThat(result.nodes.single().bounds).isEqualTo(CapturedBounds(0, 0, 224, 224))
    }

    @Test
    fun `M skip the painter W decompose() { image privacy masks every image }`() {
        // Given
        imageNode(bitmap(100, 100))

        // When
        testedDecomposer.decompose(mockHost, request(imagePrivacy = ImagePrivacy.MASK_ALL))

        // Then
        verify(mockSemanticsUtils, never()).resolveSemanticsPainter(any(), any())
    }

    @Test
    fun `M crop image to painter viewport W decompose() { crop inside padding }`() {
        // Given
        val stubImage = imageNode(bitmap(200, 100), ContentScale.Crop, GlobalBounds(0, 0, 224, 224))
        whenever(mockSemanticsUtils.resolvePainterBounds(eq(stubImage), any(), any()))
            .thenReturn(GlobalBounds(32, 32, 160, 160))

        // When
        val image = checkNotNull(testedDecomposer.decompose(mockHost, request())).wireframes.single()

        // Then
        assertThat(image.bounds).isEqualTo(CapturedBounds(-48, 32, 320, 160))
        assertThat(image.clip?.left).isEqualTo(80L)
        assertThat(image.clip?.right).isEqualTo(80L)
    }

    @ParameterizedTest
    @CsvSource("true,true,16.0", "true,false,0.0", "false,true,0.0")
    fun `M preserve an equivalent rounded background W decompose() { flat wireframes }`(
        fakeClipEnabled: Boolean,
        fakeSameBounds: Boolean,
        fakeExpectedRadius: Double
    ) {
        // Given
        val stubNode = node(bounds = GlobalBounds(0, 0, 100, 40))
        scene(stubNode)
        val stubShape: Shape = mock()
        val stubBackground: Modifier = mock()
        val stubClipInfo: ModifierInfo = mock {
            on { modifier } doReturn FakeGraphicsLayerModifier(mapOf("clip" to fakeClipEnabled, "shape" to stubShape))
        }
        val stubBackgroundInfo: ModifierInfo = mock { on { modifier } doReturn stubBackground }
        val fakeModifiers = listOf(stubClipInfo, stubBackgroundInfo)
        whenever(stubNode.layoutInfo.getModifierInfo()).thenReturn(fakeModifiers)
        whenever(stubNode.layoutInfo.density).thenReturn(Density(1f))
        whenever(mockReflectionUtils.isBackgroundElement(stubBackground)).thenReturn(true)
        whenever(mockSemanticsUtils.resolveModifierBounds(eq(stubNode), eq(stubClipInfo), any()))
            .thenReturn(GlobalBounds(if (fakeSameBounds) 0 else 8, 0, 100, 40))
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeModifiers)).thenReturn(Color.Black.value.toLong())
        whenever(mockSemanticsUtils.resolveCornerRadius(eq(stubShape), any(), any())).thenReturn(16f)

        // When
        val result = checkNotNull(testedDecomposer.decompose(mockHost, request()))

        // Then
        val backgroundShape = result.wireframes.filterIsInstance<CapturedWireframe.Shape>().single()
        assertThat(backgroundShape.style?.cornerRadius ?: 0.0).isEqualTo(fakeExpectedRadius)
    }

    private fun imageNode(
        bitmap: Bitmap,
        contentScale: ContentScale? = null,
        bounds: GlobalBounds = GlobalBounds(10, 20, 30, 40)
    ): SemanticsNode {
        val stubImage = node(bounds = bounds)
        scene(stubImage)
        whenever(mockSemanticsUtils.isImage(stubImage)).thenReturn(true)
        whenever(mockSemanticsUtils.resolveSemanticsPainter(eq(stubImage), any()))
            .thenReturn(BitmapInfo(bitmap, false, contentScale))
        return stubImage
    }

    private fun bitmap(width: Int, height: Int): Bitmap = mock {
        on { this.width } doReturn width
        on { this.height } doReturn height
    }
}
