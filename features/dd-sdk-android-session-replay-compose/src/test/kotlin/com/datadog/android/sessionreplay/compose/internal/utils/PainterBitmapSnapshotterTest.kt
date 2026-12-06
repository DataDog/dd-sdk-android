/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.content.ComponentCallbacks
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.exceptions.base.MockitoException
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.lang.ref.Reference
import java.lang.ref.WeakReference

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class PainterBitmapSnapshotterTest {

    private val testedSnapshotter = PainterBitmapSnapshotter()

    @Mock
    private lateinit var stubBitmap: Bitmap

    @Mock
    private lateinit var mockSnapshot: Bitmap

    @Mock
    private lateinit var mockInternalLogger: InternalLogger

    @Mock
    private lateinit var mockApplicationContext: Context

    @Mock
    private lateinit var stubLayoutInfo: LayoutInfo

    @IntForgery(min = 1, max = 100)
    private var fakeWidth: Int = 0

    @IntForgery(min = 1, max = 100)
    private var fakeHeight: Int = 0

    @FloatForgery(min = 0.5f, max = 4f)
    private var fakeDensity: Float = 0f

    private lateinit var fakeLayoutDirection: LayoutDirection

    private var fakeDrawSize = Size.Zero

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeLayoutDirection = forge.anElementFrom(LayoutDirection.Ltr, LayoutDirection.Rtl)
        whenever(stubBitmap.width) doReturn fakeWidth
        whenever(stubBitmap.height) doReturn fakeHeight
        whenever(stubLayoutInfo.density) doReturn Density(fakeDensity)
        whenever(stubLayoutInfo.layoutDirection) doReturn fakeLayoutDirection
        fakeDrawSize = Size(fakeWidth.toFloat(), fakeHeight.toFloat())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M draw painter with modifier tint and layout context W snapshot()`(hasTint: Boolean) {
        // Given
        val stubColorFilter = if (hasTint) mock<ColorFilter>() else null
        val fakePainter = RecordingPainter()
        val mockBitmapCanvases = mutableListOf<Canvas>()
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java, { mockCanvas, context ->
                if (context.arguments().firstOrNull() === mockSnapshot) mockBitmapCanvases.add(mockCanvas)
            }).use {
                // When
                val result = testedSnapshotter.snapshotMask(fakePainter, stubColorFilter)

                // Then
                assertThat(result).isSameAs(mockSnapshot)
                assertThat(fakePainter.drawnSize).isEqualTo(Size(fakeWidth.toFloat(), fakeHeight.toFloat()))
                assertThat(fakePainter.drawnDensity).isEqualTo(stubLayoutInfo.density.density)
                assertThat(fakePainter.drawnLayoutDirection).isEqualTo(fakeLayoutDirection)
                assertThat(fakePainter.appliedFilter).isSameAs(stubColorFilter)
                assertThat(fakePainter.drawnCanvas).isSameAs(mockBitmapCanvases.single())
                verify(mockBitmapCanvases.single(), never()).drawColor(any())
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M recycle snapshot and log W snapshot() { painter cannot draw }`(
        invalidArgument: Boolean,
        @StringForgery fakeMessage: String
    ) {
        // Given
        val fakeException = if (invalidArgument) {
            IllegalArgumentException(fakeMessage)
        } else {
            IllegalStateException(fakeMessage)
        }
        val fakePainter = RecordingPainter(fakeException)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                // When
                val result = testedSnapshotter.snapshotMask(fakePainter)

                // Then
                assertThat(result).isNull()
                verify(mockSnapshot).recycle()
                mockInternalLogger.verifyLog(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.MAINTAINER,
                    "Failed to snapshot Compose painter",
                    throwable = fakeException,
                    onlyOnce = true
                )
            }
        }
    }

    @Test
    fun `M recycle snapshot and log W snapshot() { canvas cannot start drawing }`(@StringForgery fakeMessage: String) {
        // Given
        val fakeException = IllegalStateException(fakeMessage)
        val fakePainter = RecordingPainter()
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java, { mockCanvas, context ->
                if (context.arguments().firstOrNull() === mockSnapshot) {
                    whenever(mockCanvas.save()).thenThrow(fakeException)
                }
            }).use {
                // When
                val result = testedSnapshotter.snapshotMask(fakePainter)

                // Then
                assertThat(result).isNull()
                assertThat(fakePainter.drawnSize).isNull()
                verify(mockSnapshot).recycle()
                mockInternalLogger.verifyLog(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.MAINTAINER,
                    "Failed to snapshot Compose painter",
                    throwable = fakeException,
                    onlyOnce = true
                )
            }
        }
    }

    @Test
    fun `M log and return null W snapshot() { bitmap allocation fails }`(@StringForgery fakeMessage: String) {
        // Given
        val fakeException = IllegalArgumentException(fakeMessage)
        val fakePainter = RecordingPainter()
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenThrow(fakeException)

            // When
            val result = testedSnapshotter.snapshotMask(fakePainter)

            // Then
            assertThat(result).isNull()
            assertThat(fakePainter.drawnSize).isNull()
            verifyNoInteractions(mockSnapshot)
            mockInternalLogger.verifyLog(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                "Failed to snapshot Compose painter",
                throwable = fakeException,
                onlyOnce = true
            )
        }
    }

    @Test
    fun `M recycle snapshot and log W snapshot() { canvas cannot be created }`(@StringForgery fakeMessage: String) {
        // Given
        val fakeException = RuntimeException(fakeMessage)
        val fakePainter = RecordingPainter()
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java, { _, context ->
                if (context.arguments().firstOrNull() === mockSnapshot) throw fakeException
            }).use {
                // When
                val result = testedSnapshotter.snapshotMask(fakePainter)

                // Then
                assertThat(result).isNull()
                assertThat(fakePainter.drawnSize).isNull()
                verify(mockSnapshot).recycle()
                // Mockito wraps the failure of a construction initializer in a MockitoException.
                mockInternalLogger.verifyLog(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.MAINTAINER,
                    "Failed to snapshot Compose painter",
                    throwableClass = MockitoException::class.java,
                    onlyOnce = true
                )
            }
        }
    }

    @Test
    fun `M recycle snapshot and log W snapshot() { painter throws unexpected exception }`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val fakeException = RuntimeException(fakeMessage)
        val fakePainter = RecordingPainter(fakeException)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                // When
                val result = testedSnapshotter.snapshotMask(fakePainter)

                // Then
                assertThat(result).isNull()
                verify(mockSnapshot).recycle()
                mockInternalLogger.verifyLog(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.MAINTAINER,
                    "Failed to snapshot Compose painter",
                    throwable = fakeException,
                    onlyOnce = true
                )
            }
        }
    }

    @Test
    fun `M recycle snapshot and log W snapshot() { apply observer of other code throws }`(
        @StringForgery fakeMessage: String,
        forge: Forge
    ) {
        // Given
        val fakeException = RuntimeException(fakeMessage)
        val fakePainter = RecordingPainter()
        val fakeState = mutableStateOf(forge.anInt())
        val failingObserver = Snapshot.registerApplyObserver { _, _ -> throw fakeException }
        try {
            fakeState.value = fakeState.value xor 1
            mockStatic(Bitmap::class.java).use { bitmapFactory ->
                bitmapFactory.`when`<Bitmap> {
                    Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
                }.thenReturn(mockSnapshot)
                mockConstruction(Canvas::class.java).use {
                    // When
                    val result = testedSnapshotter.snapshotMask(fakePainter)

                    // Then
                    assertThat(result).isNull()
                    assertThat(fakePainter.drawnSize).isNull()
                    verify(mockSnapshot).recycle()
                    mockInternalLogger.verifyLog(
                        InternalLogger.Level.ERROR,
                        InternalLogger.Target.MAINTAINER,
                        "Failed to observe Compose state changes",
                        throwable = fakeException,
                        onlyOnce = true
                    )
                }
            }
        } finally {
            failingObserver.dispose()
        }
    }

    @Test
    fun `M stop observer and log W startUntilCollected() { apply observer of other code throws once started }`(
        @StringForgery fakeMessage: String,
        forge: Forge
    ) {
        // Given
        val fakeException = RuntimeException(fakeMessage)
        val fakeState = mutableStateOf(forge.anInt())
        val stateObserver = SnapshotStateObserver { it() }
        var applyCount = 0
        val failingObserver = Snapshot.registerApplyObserver { _, _ ->
            if (applyCount++ == 0) fakeState.value = fakeState.value xor 1 else throw fakeException
        }
        fakeState.value = fakeState.value xor 1

        // When
        val result = try {
            stateObserver.startUntilCollected(WeakReference(Any()), mockInternalLogger)
        } finally {
            failingObserver.dispose()
        }
        var notificationCount = 0
        val fakeScope = Any()
        stateObserver.observeReads(fakeScope, { _: Any -> notificationCount++ }) { fakeState.value }
        fakeState.value = fakeState.value xor 1
        Snapshot.sendApplyNotifications()

        // Then
        assertThat(result).isFalse()
        assertThat(applyCount).isEqualTo(2)
        assertThat(notificationCount).isZero()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            "Failed to observe Compose state changes",
            throwable = fakeException,
            onlyOnce = true
        )
        Reference.reachabilityFence(fakeScope)
    }

    @Test
    fun `M return null W snapshot() { recycled source }`() {
        // Given
        whenever(stubBitmap.isRecycled) doReturn true

        // When
        val result = testedSnapshotter.snapshotMask(RecordingPainter())

        // Then
        assertThat(result).isNull()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M return null W snapshot() { empty source }`(zeroWidth: Boolean) {
        // Given
        if (zeroWidth) {
            whenever(stubBitmap.width) doReturn 0
        } else {
            whenever(stubBitmap.height) doReturn 0
        }

        // When
        val result = testedSnapshotter.snapshotMask(RecordingPainter())

        // Then
        assertThat(result).isNull()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M reuse unchanged snapshot W snapshot() twice`(hasTint: Boolean) {
        // Given
        val fakePainter = RecordingPainter()
        val stubTint = if (hasTint) mock<ColorFilter>() else null
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                // When
                val first = testedSnapshotter.snapshotMask(fakePainter, stubTint)
                val second = testedSnapshotter.snapshotMask(fakePainter, stubTint)

                // Then
                assertThat(first).isSameAs(mockSnapshot)
                assertThat(second).isSameAs(first)
                assertThat(fakePainter.drawCount).isEqualTo(1)
                bitmapFactory.verify { Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888) }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Change::class)
    fun `M invalidate changed snapshot W snapshot() twice`(change: Change, forge: Forge) {
        // Given
        val fakeState = mutableStateOf(forge.anInt())
        val fakeInvalidation = mutableStateOf(Unit, neverEqualPolicy())
        val fakePainter = RecordingPainter(observedStates = listOf(fakeState, fakeInvalidation))
        val mockSecondSnapshot = mock<Bitmap>()
        var fakeTargetSize = fakeDrawSize
        var fakeAlpha = 1f
        var stubTint: ColorFilter? = null
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot, mockSecondSnapshot)
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth + 1, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSecondSnapshot)
            mockConstruction(Canvas::class.java).use {
                val first = testedSnapshotter.snapshotMask(fakePainter, stubTint, fakeTargetSize, fakeAlpha)
                when (change) {
                    Change.MASK_CONTENT -> whenever(stubBitmap.generationId).thenReturn(forge.anInt(min = 1))
                    Change.INTRINSIC_STATE -> fakeState.value = fakeState.value xor 1
                    Change.INVALIDATION_STATE -> fakeInvalidation.value = Unit
                    Change.TINT -> stubTint = mock()
                    Change.SIZE -> fakeTargetSize = Size(fakeWidth + 1f, fakeHeight.toFloat())
                    Change.ALPHA -> fakeAlpha = forge.aFloat(min = 0.1f, max = 0.9f)
                    Change.DENSITY -> whenever(stubLayoutInfo.density).thenReturn(Density(fakeDensity + 1f))
                    Change.DIRECTION -> whenever(stubLayoutInfo.layoutDirection).thenReturn(
                        if (fakeLayoutDirection == LayoutDirection.Rtl) LayoutDirection.Ltr else LayoutDirection.Rtl
                    )
                }
                Snapshot.sendApplyNotifications()

                // When
                val second = testedSnapshotter.snapshotMask(fakePainter, stubTint, fakeTargetSize, fakeAlpha)

                // Then
                assertThat(first).isSameAs(mockSnapshot)
                assertThat(second).isSameAs(mockSecondSnapshot)
                assertThat(fakePainter.drawCount).isEqualTo(2)
            }
        }
    }

    @Test
    fun `M reuse snapshot W snapshot() twice { unobserved state changed }`(forge: Forge) {
        // Given
        val fakeObservedState = mutableStateOf(forge.anInt())
        val fakeUnobservedState = mutableStateOf(Unit, neverEqualPolicy())
        val fakePainter = RecordingPainter(observedStates = listOf(fakeObservedState))
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                val first = testedSnapshotter.snapshotMask(fakePainter)
                fakeUnobservedState.value = Unit
                Snapshot.sendApplyNotifications()

                // When
                val second = testedSnapshotter.snapshotMask(fakePainter)

                // Then
                assertThat(second).isSameAs(first)
                assertThat(fakePainter.drawCount).isEqualTo(1)
            }
        }
    }

    @Test
    fun `M stop observing state W snapshot() { snapshotter collected }`(forge: Forge) {
        // Given
        val fakeState = mutableStateOf(forge.anInt())
        val stateObserver = SnapshotStateObserver { it() }
        val fakeSnapshotterRef = WeakReference(startedSnapshotter(stateObserver))
        var notificationCount = 0
        val fakeScope = Any()
        stateObserver.observeReads(fakeScope, { _: Any -> notificationCount++ }) { fakeState.value }
        fakeSnapshotterRef.awaitCollection()

        // When
        repeat(2) {
            fakeState.value = fakeState.value xor 1
            Snapshot.sendApplyNotifications()
        }

        // Then
        assertThat(fakeSnapshotterRef.get()).isNull()
        assertThat(notificationCount).isEqualTo(1)
        Reference.reachabilityFence(fakeScope)
    }

    @Test
    fun `M keep observing state W snapshot() { snapshotter in use }`(forge: Forge) {
        // Given
        val fakeState = mutableStateOf(forge.anInt())
        val stateObserver = SnapshotStateObserver { it() }
        val fakeSnapshotter = startedSnapshotter(stateObserver)
        var notificationCount = 0
        val fakeScope = Any()
        stateObserver.observeReads(fakeScope, { _: Any -> notificationCount++ }) { fakeState.value }
        WeakReference(fakeSnapshotter).awaitCollection()

        // When
        repeat(2) {
            fakeState.value = fakeState.value xor 1
            Snapshot.sendApplyNotifications()
        }

        // Then
        assertThat(notificationCount).isEqualTo(2)
        Reference.reachabilityFence(fakeSnapshotter)
        Reference.reachabilityFence(fakeScope)
    }

    @Test
    fun `M keep encoded bitmap alive after eviction W snapshot()`() {
        // Given
        val fakeEntryBytes = fakeSnapshotBytes()
        val testedSmallCache = PainterBitmapSnapshotter(2 * fakeEntryBytes)
        whenever(mockSnapshot.allocationByteCount).thenReturn(fakeEntryBytes)
        val fakeFirstPainter = RecordingPainter()
        val fakeEvictedPainter = RecordingPainter()
        val fakeLastPainter = RecordingPainter()
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                testedSmallCache.snapshotMask(fakeFirstPainter)
                testedSmallCache.snapshotMask(fakeEvictedPainter)
                // Reading a snapshot again ends the scan, which leaves the other snapshot free to evict.
                testedSmallCache.snapshotMask(fakeFirstPainter)

                // When
                testedSmallCache.snapshotMask(fakeLastPainter)
                testedSmallCache.snapshotMask(fakeEvictedPainter)

                // Then
                assertThat(fakeEvictedPainter.drawCount).isEqualTo(2)
                assertThat(fakeFirstPainter.drawCount).isEqualTo(1)
                verify(mockSnapshot, never()).recycle()
            }
        }
    }

    @Test
    fun `M keep serving cached snapshots W snapshot() { scan over more snapshots than fit }`() {
        // Given
        val fakeEntryBytes = fakeSnapshotBytes()
        val testedSmallCache = PainterBitmapSnapshotter(SNAPSHOTS_PER_BUDGET * fakeEntryBytes)
        whenever(mockSnapshot.allocationByteCount).thenReturn(fakeEntryBytes)
        val fakePainters = List(SNAPSHOTS_PER_BUDGET + 2) { RecordingPainter() }
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                // When
                repeat(3) { _ -> fakePainters.forEach { painter -> testedSmallCache.snapshotMask(painter) } }

                // Then
                val fakeUncachedCount = fakePainters.size - SNAPSHOTS_PER_BUDGET
                assertThat(fakePainters.sumOf { painter -> painter.drawCount })
                    .isEqualTo(fakePainters.size + 2 * fakeUncachedCount)
            }
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `M drop every snapshot W trimMemory() { level asks to release everything }`(forge: Forge) {
        // Given
        val fakeLevel = forge.anElementFrom(
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        )

        // When
        val drawCounts = drawCountsAfterTrim(fakeLevel)

        // Then
        assertThat(drawCounts).containsOnly(2)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `M keep the most recently used half W trimMemory() { running low }`() {
        // When
        val drawCounts = drawCountsAfterTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

        // Then
        assertThat(drawCounts).containsExactly(2, 2, 1, 1)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `M keep three quarters W trimMemory() { moderate }`(forge: Forge) {
        // Given
        val fakeLevel = forge.anElementFrom(
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
        )

        // When
        val drawCounts = drawCountsAfterTrim(fakeLevel)

        // Then
        assertThat(drawCounts).containsExactly(2, 1, 1, 1)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `M keep every snapshot W trimMemory() { interface hidden }`() {
        // When
        val drawCounts = drawCountsAfterTrim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

        // Then
        assertThat(drawCounts).containsOnly(1)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `M register callbacks that trim this snapshotter once W registerMemoryCallbacks() twice`() {
        // Given
        val fakeEntryBytes = fakeSnapshotBytes()
        val testedSmallCache = PainterBitmapSnapshotter(SNAPSHOTS_PER_BUDGET * fakeEntryBytes)
        whenever(mockSnapshot.allocationByteCount).thenReturn(fakeEntryBytes)
        val fakePainter = RecordingPainter()
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                testedSmallCache.snapshotMask(fakePainter)

                // When
                testedSmallCache.registerMemoryCallbacks(mockApplicationContext, mockInternalLogger)
                testedSmallCache.registerMemoryCallbacks(mockApplicationContext, mockInternalLogger)
                argumentCaptor<ComponentCallbacks> {
                    verify(mockApplicationContext).registerComponentCallbacks(capture())
                    (firstValue as ComponentCallbacks2).onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
                }
                testedSmallCache.snapshotMask(fakePainter)

                // Then
                assertThat(fakePainter.drawCount).isEqualTo(2)
            }
        }
    }

    @Test
    fun `M clear observed state W snapshot() { cache has no room for the snapshot }`() {
        // Given
        val fakeEntryBytes = fakeSnapshotBytes()
        val spyStateObserver = spy(SnapshotStateObserver { it() })
        val testedSmallCache = PainterBitmapSnapshotter(SNAPSHOTS_PER_BUDGET * fakeEntryBytes, spyStateObserver)
        whenever(mockSnapshot.allocationByteCount).thenReturn(fakeEntryBytes)
        val fakePainters = List(SNAPSHOTS_PER_BUDGET + 1) { RecordingPainter() }
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                // When
                fakePainters.forEach { painter -> testedSmallCache.snapshotMask(painter) }

                // Then
                verify(spyStateObserver).clear(any())
            }
        }
    }

    @Test
    fun `M snapshot W snapshot() { draw size at snapshot budget }`() {
        // Given
        val fakePainter = RecordingPainter()
        val testedBudgetCache = PainterBitmapSnapshotter(SNAPSHOTS_PER_BUDGET * ARGB_BYTES * fakeWidth * fakeHeight)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                // When
                val result = testedBudgetCache.snapshotMask(fakePainter)

                // Then
                assertThat(result).isSameAs(mockSnapshot)
            }
        }
    }

    @Test
    fun `M return null without drawing W snapshot() { draw size above snapshot budget }`() {
        // Given
        val fakePainter = RecordingPainter()
        val testedBudgetCache = PainterBitmapSnapshotter(SNAPSHOTS_PER_BUDGET * ARGB_BYTES * fakeWidth * fakeHeight)

        // When
        val result = testedBudgetCache.snapshotMask(fakePainter, drawSize = Size(fakeWidth + 1f, fakeHeight.toFloat()))

        // Then
        assertThat(result).isNull()
        assertThat(fakePainter.drawCount).isZero()
        verifyNoInteractions(mockInternalLogger)
    }

    @ParameterizedTest
    @ValueSource(floats = [0f, -1f, Float.NaN, Float.POSITIVE_INFINITY])
    fun `M return null without drawing W snapshot() { unusable draw size }`(fakeInvalidDimension: Float) {
        // Given
        val fakePainter = RecordingPainter()

        // When
        val result = testedSnapshotter.snapshotMask(
            fakePainter,
            drawSize = Size(fakeInvalidDimension, fakeHeight.toFloat())
        )

        // Then
        assertThat(result).isNull()
        assertThat(fakePainter.drawCount).isZero()
    }

    private fun PainterBitmapSnapshotter.snapshotMask(
        painter: Painter,
        colorFilter: ColorFilter? = null,
        drawSize: Size = fakeDrawSize,
        alpha: Float = 1f
    ): Bitmap? = snapshot(stubBitmap, painter, stubLayoutInfo, drawSize, alpha, colorFilter, mockInternalLogger)

    private fun startedSnapshotter(stateObserver: SnapshotStateObserver): PainterBitmapSnapshotter {
        val snapshotter = PainterBitmapSnapshotter(stateObserver = stateObserver)
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                snapshotter.snapshotMask(RecordingPainter())
            }
        }
        return snapshotter
    }

    // Fills a cache of SNAPSHOTS_PER_BUDGET snapshots with one snapshot per painter, trims it, then reads every
    // snapshot again in the same order and returns how often each painter has been drawn.
    private fun drawCountsAfterTrim(level: Int): List<Int> {
        val fakeEntryBytes = fakeSnapshotBytes()
        val testedSmallCache = PainterBitmapSnapshotter(SNAPSHOTS_PER_BUDGET * fakeEntryBytes)
        whenever(mockSnapshot.allocationByteCount).thenReturn(fakeEntryBytes)
        val fakePainters = List(SNAPSHOTS_PER_BUDGET) { RecordingPainter() }
        mockStatic(Bitmap::class.java).use { bitmapFactory ->
            bitmapFactory.`when`<Bitmap> {
                Bitmap.createBitmap(fakeWidth, fakeHeight, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockSnapshot)
            mockConstruction(Canvas::class.java).use {
                fakePainters.forEach { painter -> testedSmallCache.snapshotMask(painter) }

                testedSmallCache.trimMemory(level)
                fakePainters.forEach { painter -> testedSmallCache.snapshotMask(painter) }
            }
        }
        return fakePainters.map { painter -> painter.drawCount }
    }

    // The bytes one snapshot takes in the cache, which is also the largest a snapshot may take in a cache that
    // holds SNAPSHOTS_PER_BUDGET of them.
    private fun fakeSnapshotBytes(): Int =
        (SNAPSHOTS_PER_BUDGET * ARGB_BYTES * fakeWidth * fakeHeight).coerceAtLeast(MIN_ENTRY_BYTES)

    private fun WeakReference<*>.awaitCollection() {
        repeat(GC_ATTEMPTS) {
            if (get() != null) System.gc()
        }
    }

    internal enum class Change {
        MASK_CONTENT, INTRINSIC_STATE, INVALIDATION_STATE, TINT, SIZE, ALPHA, DENSITY, DIRECTION
    }

    private class RecordingPainter(
        private val failure: RuntimeException? = null,
        private val observedStates: List<State<*>> = emptyList()
    ) : Painter() {
        var drawCount = 0
        var drawnSize: Size? = null
        var drawnDensity: Float? = null
        var drawnLayoutDirection: LayoutDirection? = null
        var appliedFilter: ColorFilter? = null
        var drawnCanvas: Canvas? = null

        override val intrinsicSize: Size = Size.Unspecified

        override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
            appliedFilter = colorFilter
            return true
        }

        override fun DrawScope.onDraw() {
            failure?.let { throw it }
            drawCount++
            observedStates.forEach { it.value }
            drawnSize = size
            drawnDensity = density
            drawnLayoutDirection = layoutDirection
            drawnCanvas = drawContext.canvas.nativeCanvas
        }
    }

    private companion object {
        // Mirrors PainterBitmapSnapshotter: a snapshot may use at most a quarter of the cache.
        const val SNAPSHOTS_PER_BUDGET = 4
        const val ARGB_BYTES = 4
        const val MIN_ENTRY_BYTES = 4096
        const val GC_ATTEMPTS = 10
    }
}
