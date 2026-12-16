/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.mapper

import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.recorder.aMockView
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.sessionreplay.recorder.mapper.BaseAsyncBackgroundWireframeMapper.Companion.PREFIX_BACKGROUND_DRAWABLE
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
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
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ViewWireframeMapperTest : LegacyBaseWireframeMapperTest() {

    lateinit var testedWireframeMapper: ViewWireframeMapper

    @Forgery
    lateinit var fakeBounds: GlobalBounds

    @LongForgery
    var fakeWireframeId: Long = 0L

    @BeforeEach
    fun `set up`() {
        testedWireframeMapper = ViewWireframeMapper(
            mockViewIdentifierResolver,
            mockColorStringFormatter,
            mockViewBoundsResolver,
            mockDrawableToColorMapper
        )
    }

    // TODO flaky ?!
    @Test
    fun `M resolve nothing W map() { no drawable }`(forge: Forge) {
        // Given
        val mockView: View = forge.aMockView()
        whenever(
            mockViewBoundsResolver.resolveViewGlobalBounds(
                mockView,
                fakeMappingContext.systemInformation.screenDensity
            )
        ) doReturn fakeBounds
        whenever(mockViewIdentifierResolver.resolveViewId(mockView)) doReturn fakeWireframeId

        // When
        val wireframes = testedWireframeMapper.map(
            mockView,
            fakeMappingContext,
            mockAsyncJobStatusCallback,
            mockInternalLogger
        )

        // Then
        assertThat(wireframes).isEmpty()
    }

    @Test
    fun `M resolve a ShapeWireframe with shapeStyle W map { ColorDrawable }`(
        forge: Forge,
        @IntForgery(0, 0xFFFFFF) fakeBackgroundColor: Int,
        @StringForgery(regex = "#[0-9A-Z]{8}") fakeBackgroundColorString: String
    ) {
        // Given
        val fakeViewAlpha = forge.aFloat(min = 0f, max = 1f)
        val mockDrawable = mock<ColorDrawable>()
        val mockView = forge.aMockView<View>().apply {
            whenever(this.background).thenReturn(mockDrawable)
            whenever(this.alpha).thenReturn(fakeViewAlpha)
        }
        whenever(
            mockViewBoundsResolver.resolveViewGlobalBounds(
                mockView,
                fakeMappingContext.systemInformation.screenDensity
            )
        ) doReturn fakeBounds
        whenever(mockDrawableToColorMapper.mapDrawableToColor(mockDrawable, mockInternalLogger))
            .doReturn(fakeBackgroundColor)
        whenever(mockColorStringFormatter.formatColorAsHexString(fakeBackgroundColor))
            .doReturn(fakeBackgroundColorString)
        whenever(mockViewIdentifierResolver.resolveViewId(mockView)) doReturn fakeWireframeId

        // When
        val shapeWireframes = testedWireframeMapper.map(
            mockView,
            fakeMappingContext,
            mockAsyncJobStatusCallback,
            mockInternalLogger
        )

        // Then
        val expectedWireframe = MobileSegment.Wireframe.ShapeWireframe(
            id = fakeWireframeId,
            x = fakeBounds.x,
            y = fakeBounds.y,
            width = fakeBounds.width,
            height = fakeBounds.height,
            shapeStyle = MobileSegment.ShapeStyle(
                backgroundColor = fakeBackgroundColorString,
                opacity = fakeViewAlpha,
                cornerRadius = null
            )
        )

        assertThat(shapeWireframes).isEqualTo(listOf(expectedWireframe))
    }

    @Test
    fun `M capture a container background W map() { gradient without a solid color }`(
        @Mock mockView: ViewGroup,
        @IntForgery(min = 1) fakeWidth: Int,
        @IntForgery(min = 1) fakeHeight: Int
    ) {
        // Given
        val gradient = GradientDrawable()
        val mappingContext = fakeMappingContext.copy(imagePrivacy = ImagePrivacy.MASK_ALL)
        whenever(mockView.background) doReturn gradient
        whenever(mockView.width) doReturn fakeWidth
        whenever(mockView.height) doReturn fakeHeight
        whenever(mockDrawableToColorMapper.mapDrawableToColor(gradient, mockInternalLogger)) doReturn null
        whenever(
            mockViewBoundsResolver.resolveViewGlobalBounds(mockView, mappingContext.systemInformation.screenDensity)
        )
            .thenReturn(fakeBounds)

        // When
        testedWireframeMapper.map(mockView, mappingContext, mockAsyncJobStatusCallback, mockInternalLogger)

        // Then
        verify(mappingContext.imageWireframeHelper).createImageWireframeByDrawable(
            view = eq(mockView),
            imagePrivacy = eq(ImagePrivacy.MASK_ALL),
            currentWireframeIndex = eq(0),
            x = eq(fakeBounds.x),
            y = eq(fakeBounds.y),
            width = eq(fakeWidth),
            height = eq(fakeHeight),
            usePIIPlaceholder = eq(false),
            drawable = eq(gradient),
            drawableCopier = any(),
            asyncJobStatusCallback = eq(mockAsyncJobStatusCallback),
            clipping = eq(MobileSegment.WireframeClip()),
            shapeStyle = isNull(),
            border = isNull(),
            prefix = eq(PREFIX_BACKGROUND_DRAWABLE),
            customResourceIdCacheKey = isNull()
        )
    }
}
