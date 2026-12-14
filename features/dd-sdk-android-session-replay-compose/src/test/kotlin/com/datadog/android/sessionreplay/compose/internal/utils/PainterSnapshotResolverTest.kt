/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.paint
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.platform.isDebugInspectorInfoEnabled
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.IntSize
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class PainterSnapshotResolverTest {

    private lateinit var testedResolver: PainterSnapshotResolver

    @Mock
    private lateinit var mockPainterBitmapSnapshotter: PainterBitmapSnapshotter

    @Mock
    private lateinit var mockSemanticsNode: SemanticsNode

    @Mock
    private lateinit var mockLayoutInfo: LayoutInfo

    @Mock
    private lateinit var mockCoordinates: LayoutCoordinates

    @Mock
    private lateinit var mockPainter: VectorPainter

    @Mock
    private lateinit var mockBitmapPainter: BitmapPainter

    @Mock
    private lateinit var mockMask: Bitmap

    @Mock
    private lateinit var mockSnapshot: Bitmap

    @Mock
    private lateinit var mockInternalLogger: InternalLogger

    @Mock
    private lateinit var mockApplicationContext: Context

    @BeforeEach
    fun `set up`() {
        whenever(mockSemanticsNode.layoutInfo) doReturn mockLayoutInfo
        whenever(mockMask.config) doReturn Bitmap.Config.ALPHA_8
        testedResolver = PainterSnapshotResolver(mockPainterBitmapSnapshotter)
    }

    @Test
    fun `M register memory callbacks of the snapshotter W registerMemoryCallbacks()`() {
        // When
        testedResolver.registerMemoryCallbacks(mockApplicationContext, mockInternalLogger)

        // Then
        verify(mockPainterBitmapSnapshotter).registerMemoryCallbacks(mockApplicationContext, mockInternalLogger)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M snapshot painter with modifier tint and alpha W resolveSnapshot()`(hasTint: Boolean, forge: Forge) {
        // Given
        val stubTint = if (hasTint) mock<ColorFilter>() else null
        val fakeAlpha = forge.aFloat(min = 0.1f, max = 1f)
        val fakeDrawSize = Size(forge.anInt(min = 1, max = 100).toFloat(), forge.anInt(min = 1, max = 100).toFloat())
        val fakeContentScale = forge.anElementFrom(ContentScale.Crop, ContentScale.Fit, ContentScale.Inside)
        whenever(mockPainter.intrinsicSize) doReturn fakeDrawSize
        whenever(mockSemanticsNode.size) doReturn IntSize(fakeDrawSize.width.toInt(), fakeDrawSize.height.toInt())
        val stubPainterInfo = stubPaintModifier(stubTint, fakeAlpha)
        whenever(
            mockPainterBitmapSnapshotter.snapshot(
                mockMask,
                mockPainter,
                mockLayoutInfo,
                fakeDrawSize,
                fakeAlpha,
                stubTint,
                mockInternalLogger
            )
        ) doReturn mockSnapshot

        // When
        val result = testedResolver.resolveSnapshot(
            mockMask,
            mockPainter,
            mockSemanticsNode,
            stubPainterInfo,
            fakeContentScale,
            mockInternalLogger
        )

        // Then
        assertThat(result).isSameAs(mockSnapshot)
        assertThat(isDebugInspectorInfoEnabled).isFalse()
    }

    @Test
    fun `M draw at node size W resolveSnapshot() { unspecified intrinsic size }`(
        @IntForgery(min = 1, max = 100) fakeWidth: Int,
        @IntForgery(min = 1, max = 100) fakeHeight: Int
    ) {
        // Given
        val fakeNodeSize = Size(fakeWidth.toFloat(), fakeHeight.toFloat())
        whenever(mockPainter.intrinsicSize) doReturn Size.Unspecified
        whenever(mockSemanticsNode.size) doReturn IntSize(fakeWidth, fakeHeight)
        val stubPainterInfo = stubPaintModifier(null, 1f)
        whenever(
            mockPainterBitmapSnapshotter.snapshot(
                mockMask,
                mockPainter,
                mockLayoutInfo,
                fakeNodeSize,
                1f,
                null,
                mockInternalLogger
            )
        ) doReturn mockSnapshot

        // When
        val result = testedResolver.resolveSnapshot(
            mockMask,
            mockPainter,
            mockSemanticsNode,
            stubPainterInfo,
            null,
            mockInternalLogger
        )

        // Then
        assertThat(result).isSameAs(mockSnapshot)
    }

    @Test
    fun `M draw at painter node size W resolveSnapshot() { padding before the painter }`(
        @IntForgery(min = 1, max = 100) fakeWidth: Int,
        @IntForgery(min = 1, max = 100) fakeHeight: Int,
        @IntForgery(min = 1, max = 50) fakePadding: Int
    ) {
        // Given
        val fakePainterSize = Size(fakeWidth.toFloat(), fakeHeight.toFloat())
        whenever(mockPainter.intrinsicSize) doReturn Size.Unspecified
        whenever(mockSemanticsNode.size) doReturn IntSize(fakeWidth + 2 * fakePadding, fakeHeight + 2 * fakePadding)
        val stubPainterInfo = stubPaintModifier(null, 1f, IntSize(fakeWidth, fakeHeight))
        whenever(
            mockPainterBitmapSnapshotter.snapshot(
                mockMask,
                mockPainter,
                mockLayoutInfo,
                fakePainterSize,
                1f,
                null,
                mockInternalLogger
            )
        ) doReturn mockSnapshot

        // When
        val result = testedResolver.resolveSnapshot(
            mockMask,
            mockPainter,
            mockSemanticsNode,
            stubPainterInfo,
            null,
            mockInternalLogger
        )

        // Then
        assertThat(result).isSameAs(mockSnapshot)
    }

    @Test
    fun `M log and return null W resolveSnapshot() { custom scale fails }`(
        @StringForgery fakeMessage: String,
        @IntForgery(min = 1, max = 100) fakeDimension: Int,
        forge: Forge
    ) {
        // Given
        val fakeSize = Size(fakeDimension.toFloat(), fakeDimension.toFloat())
        val stubScale = mock<ContentScale>()
        val fakeException = forge.anElementFrom(
            AssertionError(fakeMessage),
            LinkageError(fakeMessage),
            IllegalStateException(fakeMessage)
        )
        whenever(mockPainter.intrinsicSize) doReturn fakeSize
        whenever(mockSemanticsNode.size) doReturn IntSize(fakeDimension, fakeDimension)
        whenever(stubScale.computeScaleFactor(fakeSize, fakeSize)).thenAnswer { throw fakeException }

        // When
        val result = testedResolver.resolveSnapshot(
            mockMask,
            mockPainter,
            mockSemanticsNode,
            null,
            stubScale,
            mockInternalLogger
        )

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockPainterBitmapSnapshotter)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            "Failed to resolve Compose painter size",
            throwable = fakeException,
            onlyOnce = true
        )
    }

    @Test
    fun `M propagate error W resolveSnapshot() { custom scale throws fatal error }`(
        @StringForgery fakeMessage: String,
        @IntForgery(min = 1, max = 100) fakeDimension: Int,
        forge: Forge
    ) {
        // Given
        val fakeSize = Size(fakeDimension.toFloat(), fakeDimension.toFloat())
        val stubScale = mock<ContentScale>()
        val fakeError = forge.anElementFrom(OutOfMemoryError(fakeMessage), StackOverflowError(fakeMessage))
        whenever(mockPainter.intrinsicSize) doReturn fakeSize
        whenever(mockSemanticsNode.size) doReturn IntSize(fakeDimension, fakeDimension)
        whenever(stubScale.computeScaleFactor(fakeSize, fakeSize)).thenAnswer { throw fakeError }

        // When
        val thrown = assertThrows<VirtualMachineError> {
            testedResolver.resolveSnapshot(
                mockMask,
                mockPainter,
                mockSemanticsNode,
                null,
                stubScale,
                mockInternalLogger
            )
        }

        // Then
        assertThat(thrown).isSameAs(fakeError)
        verifyNoInteractions(mockPainterBitmapSnapshotter, mockInternalLogger)
    }

    @Test
    fun `M snapshot ARGB bitmap W resolveSnapshot() { color filter }`(
        @IntForgery(min = 1, max = 100) fakeWidth: Int,
        @IntForgery(min = 1, max = 100) fakeHeight: Int
    ) {
        // Given
        val stubFilter = mock<ColorFilter>()
        val fakeSize = Size(fakeWidth.toFloat(), fakeHeight.toFloat())
        whenever(mockMask.config) doReturn Bitmap.Config.ARGB_8888
        whenever(mockBitmapPainter.intrinsicSize) doReturn fakeSize
        whenever(mockSemanticsNode.size) doReturn IntSize(fakeWidth, fakeHeight)
        val stubPainterInfo = stubPaintModifier(stubFilter, 1f)
        whenever(
            mockPainterBitmapSnapshotter.snapshot(
                mockMask,
                mockBitmapPainter,
                mockLayoutInfo,
                fakeSize,
                1f,
                stubFilter,
                mockInternalLogger
            )
        ) doReturn mockSnapshot

        // When
        val result = testedResolver.resolveSnapshot(
            mockMask,
            mockBitmapPainter,
            mockSemanticsNode,
            stubPainterInfo,
            null,
            mockInternalLogger
        )

        // Then
        assertThat(result).isSameAs(mockSnapshot)
    }

    @Test
    fun `M snapshot ARGB bitmap W resolveSnapshot() { alpha }`(
        @IntForgery(min = 1, max = 100) fakeWidth: Int,
        @IntForgery(min = 1, max = 100) fakeHeight: Int,
        forge: Forge
    ) {
        // Given
        val fakeAlpha = forge.aFloat(min = 0.1f, max = 0.9f)
        val fakeSize = Size(fakeWidth.toFloat(), fakeHeight.toFloat())
        whenever(mockMask.config) doReturn Bitmap.Config.ARGB_8888
        whenever(mockBitmapPainter.intrinsicSize) doReturn fakeSize
        whenever(mockSemanticsNode.size) doReturn IntSize(fakeWidth, fakeHeight)
        val stubPainterInfo = stubPaintModifier(null, fakeAlpha)
        whenever(
            mockPainterBitmapSnapshotter.snapshot(
                mockMask,
                mockBitmapPainter,
                mockLayoutInfo,
                fakeSize,
                fakeAlpha,
                null,
                mockInternalLogger
            )
        ) doReturn mockSnapshot

        // When
        val result = testedResolver.resolveSnapshot(
            mockMask,
            mockBitmapPainter,
            mockSemanticsNode,
            stubPainterInfo,
            null,
            mockInternalLogger
        )

        // Then
        assertThat(result).isSameAs(mockSnapshot)
    }

    @Test
    fun `M snapshot ARGB vector painter W resolveSnapshot() { no color filter }`(
        @IntForgery(min = 1, max = 100) fakeWidth: Int,
        @IntForgery(min = 1, max = 100) fakeHeight: Int
    ) {
        // Given
        val fakeSize = Size(fakeWidth.toFloat(), fakeHeight.toFloat())
        whenever(mockMask.config) doReturn Bitmap.Config.ARGB_8888
        whenever(mockPainter.intrinsicSize) doReturn fakeSize
        whenever(mockSemanticsNode.size) doReturn IntSize(fakeWidth, fakeHeight)
        val stubPainterInfo = stubPaintModifier(null, 1f)
        whenever(
            mockPainterBitmapSnapshotter.snapshot(
                mockMask,
                mockPainter,
                mockLayoutInfo,
                fakeSize,
                1f,
                null,
                mockInternalLogger
            )
        ) doReturn mockSnapshot

        // When
        val result = testedResolver.resolveSnapshot(
            mockMask,
            mockPainter,
            mockSemanticsNode,
            stubPainterInfo,
            null,
            mockInternalLogger
        )

        // Then
        assertThat(result).isSameAs(mockSnapshot)
    }

    @Test
    fun `M return null W resolveSnapshot() { ARGB bitmap, no color filter, opaque }`() {
        // Given
        whenever(mockMask.config) doReturn Bitmap.Config.ARGB_8888
        val stubPainterInfo = stubPaintModifier(null, 1f)

        // When
        val result = testedResolver.resolveSnapshot(
            mockMask,
            mockBitmapPainter,
            mockSemanticsNode,
            stubPainterInfo,
            null,
            mockInternalLogger
        )

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockPainterBitmapSnapshotter)
    }

    @Test
    fun `M return null W resolveSnapshot() { unsupported bitmap config, color filter }`(forge: Forge) {
        // Given
        whenever(mockMask.config) doReturn forge.anElementFrom(Bitmap.Config.RGB_565, Bitmap.Config.HARDWARE)
        val stubPainterInfo = stubPaintModifier(mock<ColorFilter>(), 1f)

        // When
        val result = testedResolver.resolveSnapshot(
            mockMask,
            mockBitmapPainter,
            mockSemanticsNode,
            stubPainterInfo,
            null,
            mockInternalLogger
        )

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(stubPainterInfo, mockPainterBitmapSnapshotter)
    }

    private fun stubPaintModifier(
        colorFilter: ColorFilter?,
        alpha: Float,
        attachedSize: IntSize? = null
    ): ModifierInfo {
        whenever(mockCoordinates.isAttached) doReturn (attachedSize != null)
        whenever(mockCoordinates.size) doReturn (attachedSize ?: IntSize.Zero)
        return mock {
            on { modifier } doReturn Modifier.paint(mockPainter, colorFilter = colorFilter, alpha = alpha)
            on { coordinates } doReturn mockCoordinates
        }
    }
}
