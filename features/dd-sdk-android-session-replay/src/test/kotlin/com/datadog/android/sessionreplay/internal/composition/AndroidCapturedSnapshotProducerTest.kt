/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Point
import android.graphics.Rect
import android.os.IBinder
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowMetrics
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.TouchPrivacyManager
import com.datadog.android.sessionreplay.utils.ViewIdentifierResolver
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.Locale

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class AndroidCapturedSnapshotProducerTest {
    @Mock lateinit var mockWindowSource: ActiveWindowSource

    @Mock lateinit var mockScopeProvider: RumViewScopeProvider

    @Mock lateinit var mockTimeProvider: TimeProvider

    @Mock lateinit var mockTraversal: AndroidWindowTraversal

    @Mock lateinit var mockFirstWindow: View

    @Mock lateinit var mockSecondWindow: View

    @Mock lateinit var mockViewIdentifierResolver: ViewIdentifierResolver

    @Mock lateinit var mockTouchPrivacyManager: TouchPrivacyManager

    @Mock lateinit var mockLifecycleActivity: FragmentActivity

    @Mock lateinit var mockLifecycle: Lifecycle

    @Mock lateinit var mockInternalLogger: InternalLogger

    @Mock lateinit var mockFirstActivity: Activity

    @Mock lateinit var mockSecondActivity: Activity

    @Mock lateinit var mockFirstActivityWindow: Window

    @Mock lateinit var mockSecondActivityWindow: Window

    @Mock lateinit var mockDecorContext: ContextWrapper

    @Mock lateinit var mockApplicationContext: Context

    @Mock lateinit var mockLayoutInflater: LayoutInflater

    @Mock lateinit var mockFirstResources: Resources

    @Mock lateinit var mockSecondResources: Resources

    private lateinit var fakeSecondConfiguration: Configuration
    private var fakeTaskId: Int = 0
    private lateinit var fakeCopiedWindow: CapturedNativeWindow
    private lateinit var fakeContext: CaptureGenerationContext

    @BeforeEach
    fun `set up`(
        @LongForgery(min = 1L) fakeViewIdSeed: Long,
        @Forgery fakeWindow: CapturedNativeWindow,
        @IntForgery(min = 1, max = 1_000_000) fakeTaskId: Int
    ) {
        val fakeFirstConfiguration = Configuration().apply { orientation = Configuration.ORIENTATION_PORTRAIT }
        fakeSecondConfiguration = Configuration(fakeFirstConfiguration)
        whenever(mockFirstResources.configuration).thenReturn(fakeFirstConfiguration)
        whenever(mockSecondResources.configuration).thenReturn(fakeSecondConfiguration)
        this.fakeTaskId = fakeTaskId
        fakeCopiedWindow = fakeWindow
        whenever(mockViewIdentifierResolver.resolveViewId(mockFirstWindow)).thenReturn(fakeViewIdSeed)
        whenever(mockViewIdentifierResolver.resolveViewId(mockSecondWindow)).thenReturn(fakeViewIdSeed + 1L)
        fakeContext = CaptureGenerationContext(1L, 0L, Long.MAX_VALUE / 2, CaptureTimeProvider { 0L })
    }

    @Test
    fun `M return null W capture() { no active RUM view }`(@LongForgery fakeTimestamp: Long) {
        // Given
        val testedProducer = producer(scope = null, fakeDeviceTimestampMs = fakeTimestamp)

        // When
        val snapshot = testedProducer.capture(fakeContext)

        // Then
        assertThat(snapshot).isNull()
        verify(mockTouchPrivacyManager).replaceCurrentTouchOverrideAreas(emptyMap())
        verify(mockWindowSource).clearTouchPrivacy()
        verifyNoInteractions(mockTraversal, mockTimeProvider)
    }

    @Test
    fun `M return null W capture() { no windows }`(
        @StringForgery fakeViewId: String,
        @LongForgery(min = 0L) fakeOffset: Long,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val testedProducer = producer(
            windows = emptyList(),
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), fakeOffset),
            fakeDeviceTimestampMs = fakeTimestamp
        )

        // When
        val snapshot = testedProducer.capture(fakeContext)

        // Then
        assertThat(snapshot).isNull()
        verify(mockTouchPrivacyManager).replaceCurrentTouchOverrideAreas(emptyMap())
        verify(mockWindowSource).clearTouchPrivacy()
        verifyNoInteractions(mockTraversal, mockTimeProvider)
    }

    @Test
    fun `M stamp the timestamp from device time plus view offset W capture()`(
        @StringForgery fakeViewId: String,
        @LongForgery(min = 0L, max = 100_000L) fakeOffset: Long,
        @LongForgery(min = 0L, max = Long.MAX_VALUE / 2) fakeTimestamp: Long
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), fakeOffset),
            fakeDeviceTimestampMs = fakeTimestamp
        )

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.timestamp).isEqualTo(fakeTimestamp + fakeOffset)
        assertThat(snapshot.scope).isEqualTo(RumViewIdentityScope(fakeViewId))
        verify(mockTouchPrivacyManager).replaceCurrentTouchOverrideAreas(emptyMap())
    }

    @Test
    fun `M size the viewport from the first window W capture() { multiple windows }`(
        @StringForgery fakeViewId: String,
        @LongForgery(min = 0L, max = 10_000L) fakeWidth: Long,
        @LongForgery(min = 0L, max = 10_000L) fakeHeight: Long,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val fakeViewportSize = CapturedViewportSize(fakeWidth, fakeHeight)
        val testedProducer = producer(
            windows = listOf(mockFirstWindow, mockSecondWindow),
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), 0L),
            fakeDeviceTimestampMs = fakeTimestamp,
            resolveViewportSize = { window ->
                if (window === mockFirstWindow) fakeViewportSize else CapturedViewportSize(0L, 0L)
            }
        )

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.viewportSize).isEqualTo(fakeViewportSize)
    }

    @Test
    fun `M return null W capture() { every window is filtered out }`(
        @StringForgery fakeViewId: String,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), 0L),
            fakeDeviceTimestampMs = fakeTimestamp
        )
        whenever(mockTraversal.traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Filtered)

        // When
        val snapshot = testedProducer.capture(fakeContext)

        // Then
        assertThat(snapshot).isNull()
        verify(mockTraversal).traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext))
    }

    @Test
    fun `M preserve copied window order W capture() { multiple windows }`(
        @StringForgery fakeViewId: String,
        @LongForgery(min = 0L) fakeOffset: Long,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val testedProducer = producer(
            windows = listOf(mockFirstWindow, mockSecondWindow),
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), fakeOffset),
            fakeDeviceTimestampMs = fakeTimestamp
        )

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.views.single().identity.localId }).containsExactly(
            mockViewIdentifierResolver.resolveViewId(mockFirstWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockSecondWindow).toString()
        )
    }

    @Test
    fun `M capture base below dialog W capture() { activity added after its dialog }`(
        @Mock mockApplicationToken: IBinder
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6)
        )
        stubWindowToken(mockFirstWindow, mockApplicationToken)
        stubWindowToken(mockSecondWindow, mockApplicationToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        whenever(mockTraversal.traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeCopiedWindow.copy(dimAmount = 0.3), emptyMap()))

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        inOrder(mockTraversal) {
            verify(mockTraversal).traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext))
            verify(mockTraversal).traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext))
        }
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.6)
    }

    @Test
    fun `M retain other roots order W capture() { late base precedes dialog and attached popup }`(
        @Mock mockApplicationToken: IBinder,
        @Mock mockParentWindowToken: IBinder,
        @Mock mockThirdWindow: View
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow, mockThirdWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.0)
        )
        val fakeThirdId = mockViewIdentifierResolver.resolveViewId(mockFirstWindow) - 1L
        whenever(mockViewIdentifierResolver.resolveViewId(mockThirdWindow)).thenReturn(fakeThirdId)
        whenever(mockFirstWindow.windowToken).thenReturn(mockParentWindowToken)
        stubWindowToken(mockFirstWindow, mockApplicationToken)
        stubWindowToken(mockSecondWindow, mockParentWindowToken, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL)
        stubWindowToken(mockThirdWindow, mockApplicationToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.views.single().identity.localId }).containsExactly(
            fakeThirdId.toString(),
            mockViewIdentifierResolver.resolveViewId(mockFirstWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockSecondWindow).toString()
        )
        inOrder(mockTraversal) {
            verify(mockTraversal).traverseWindow(eq(mockThirdWindow), any(), any(), eq(fakeContext))
            verify(mockTraversal).traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext))
            verify(mockTraversal).traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext))
        }
    }

    @Test
    fun `M stop before traversal W capture() { generation stops during window ordering }`(
        @Mock mockApplicationToken: IBinder,
        @Mock mockGeneration: CaptureGenerationContext
    ) {
        // Given
        var fakeActive = true
        fakeContext = mockGeneration
        whenever(mockGeneration.shouldContinue()).thenAnswer { fakeActive }
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow)
        )
        val fakeParameters = WindowManager.LayoutParams().apply {
            type = WindowManager.LayoutParams.TYPE_APPLICATION
            token = mockApplicationToken
        }
        whenever(mockFirstWindow.layoutParams).thenAnswer {
            fakeActive = false
            fakeParameters
        }

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockTraversal)
        verify(mockSecondWindow, never()).layoutParams
    }

    @Test
    fun `M include wider lower windows in dim bounds W capture() { shared application token and offset }`(
        @Mock mockApplicationToken: IBinder,
        @Mock mockThirdWindow: View,
        @Mock mockPopupWindow: View,
        @Mock mockParentWindowToken: IBinder
    ) {
        // Given
        val fakeRoot = fakeCopiedWindow.views.first()
        val fakeMain = fakeCopiedWindow.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(600, 100, 100, 100))),
            dimAmount = 0.0
        )
        val fakeLower = fakeMain.copy(views = listOf(fakeRoot.copy(bounds = CapturedBounds(500, 0, 300, 300))))
        val fakeTop = fakeMain.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(620, 120, 60, 60))),
            dimAmount = 0.6
        )
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeRoot.identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow, mockThirdWindow),
            fakeCopiedWindow = fakeMain
        )
        stubWindowToken(
            mockFirstWindow,
            mockApplicationToken,
            type = WindowManager.LayoutParams.TYPE_BASE_APPLICATION,
            dimBehind = false
        )
        stubWindowToken(mockSecondWindow, mockApplicationToken, dimBehind = false)
        stubWindowToken(mockThirdWindow, mockApplicationToken)
        whenever(mockViewIdentifierResolver.resolveViewId(mockThirdWindow)).thenReturn(3L)
        whenever(mockTraversal.traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeLower, emptyMap()))
        whenever(mockTraversal.traverseWindow(eq(mockThirdWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeTop, emptyMap()))

        stubWindowToken(
            mockPopupWindow,
            mockParentWindowToken,
            type = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            dimBehind = false
        )
        whenever(mockThirdWindow.windowToken).thenReturn(mockParentWindowToken)
        whenever(mockViewIdentifierResolver.resolveViewId(mockPopupWindow)).thenReturn(4L)
        whenever(mockTraversal.traverseWindow(eq(mockPopupWindow), any(), any(), eq(fakeContext)))
            .thenReturn(
                WindowCopyResult.Present(
                    fakeMain.copy(views = listOf(fakeRoot.copy(bounds = CapturedBounds(640, 140, 20, 20)))),
                    emptyMap()
                )
            )
        val fakeInitialWindows = mockWindowSource.snapshot()
        val fakePopupWindows = fakeInitialWindows.copy(
            windows = fakeInitialWindows.windows + mockPopupWindow,
            version = 1L
        )
        val fakeFinalWindows = fakeInitialWindows.copy(version = 2L)
        whenever(mockWindowSource.isCurrent(fakePopupWindows)).thenReturn(true)
        whenever(mockWindowSource.isCurrent(fakeFinalWindows)).thenReturn(true)

        // When
        val result = testedProducer.capture(fakeContext)
        whenever(mockWindowSource.snapshot()).thenReturn(fakePopupWindows)
        val popupResult = testedProducer.capture(fakeContext)
        whenever(mockWindowSource.snapshot()).thenReturn(fakeFinalWindows)
        val dismissedResult = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.dimBounds).isEqualTo(CapturedBounds(500, 0, 300, 300))
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.0, 0.6)
        val popupSnapshot = checkNotNull(popupResult) as CapturedNativeSnapshot
        assertThat(popupSnapshot.dimBounds).isEqualTo(CapturedBounds(500, 0, 300, 300))
        assertThat(popupSnapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.0, 0.6, 0.0)
        val dismissedSnapshot = checkNotNull(dismissedResult) as CapturedNativeSnapshot
        assertThat(dismissedSnapshot.dimBounds).isEqualTo(CapturedBounds(500, 0, 300, 300))
        assertThat(dismissedSnapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.0, 0.6)
    }

    @ParameterizedTest
    @CsvSource("false, false", "true, false", "false, true")
    fun `M preserve dim bounds fallback W capture() { mixed unknown or subwindow ownership }`(
        fakeUnknownToken: Boolean,
        fakeSubwindow: Boolean,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6)
        )
        stubWindowToken(mockFirstWindow, mockFirstToken)
        stubWindowToken(
            mockSecondWindow,
            when {
                fakeUnknownToken -> null
                fakeSubwindow -> mockFirstToken
                else -> mockSecondToken
            },
            if (fakeSubwindow) {
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
            } else {
                WindowManager.LayoutParams.TYPE_APPLICATION
            }
        )

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.dimBounds).isNull()
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.6, 0.6)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M stop copying dim bounds W capture() { generation expires before or during bounds copy }`(
        fakeExpireBeforeBounds: Boolean,
        @Mock mockApplicationToken: IBinder
    ) {
        // Given
        stubWindowToken(mockFirstWindow, mockApplicationToken)
        stubWindowToken(mockSecondWindow, mockApplicationToken)
        val fakeParameters = mockFirstWindow.layoutParams
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6),
            resolveViewportSize = {
                clearInvocations(mockFirstWindow, mockSecondWindow)
                if (fakeExpireBeforeBounds) {
                    fakeContext.expire()
                } else {
                    whenever(mockFirstWindow.layoutParams).thenAnswer {
                        fakeContext.expire()
                        fakeParameters
                    }
                }
                CapturedViewportSize(300, 300)
            }
        )

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockSecondWindow)
        if (fakeExpireBeforeBounds) {
            verifyNoInteractions(mockFirstWindow)
        } else {
            verify(mockFirstWindow).layoutParams
        }
    }

    @Test
    fun `M retain only the top dialog dim W capture() { shared application token }`(
        @Mock mockApplicationToken: IBinder
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6)
        )
        stubWindowToken(mockFirstWindow, mockApplicationToken)
        stubWindowToken(mockSecondWindow, mockApplicationToken)
        whenever(mockTraversal.traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeCopiedWindow.copy(dimAmount = 0.9), emptyMap()))

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.6)
    }

    @Test
    fun `M restore the lower dialog dim W capture() { top dialog removed }`(
        @Mock mockApplicationToken: IBinder
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6)
        )
        stubWindowToken(mockFirstWindow, mockApplicationToken)
        stubWindowToken(mockSecondWindow, mockApplicationToken)
        testedProducer.capture(fakeContext)
        val fakeWindows = ActiveWindowSource.Snapshot(listOf(mockFirstWindow), 1L, 1L, 1L)
        whenever(mockWindowSource.snapshot()).thenReturn(fakeWindows)
        whenever(mockWindowSource.isCurrent(fakeWindows)).thenReturn(true)

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.6)
    }

    @ParameterizedTest
    @ValueSource(
        ints = [WindowManager.LayoutParams.TYPE_APPLICATION, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL]
    )
    fun `M retain independent or unknown window dims W capture()`(
        fakeWindowType: Int,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @BoolForgery fakeKnownTokens: Boolean
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6)
        )
        stubWindowToken(mockFirstWindow, mockFirstToken.takeIf { fakeKnownTokens }, fakeWindowType)
        stubWindowToken(
            mockSecondWindow,
            mockSecondToken.takeIf { fakeKnownTokens },
            if (fakeWindowType == WindowManager.LayoutParams.TYPE_APPLICATION) {
                WindowManager.LayoutParams.TYPE_BASE_APPLICATION
            } else {
                fakeWindowType
            }
        )

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.6, 0.6)
        inOrder(mockTraversal) {
            verify(mockTraversal).traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext))
            verify(mockTraversal).traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext))
        }
    }

    @ParameterizedTest
    @CsvSource("0.6, true, 0.0", "0.0, true, 0.0", "0.0, false, 0.6")
    fun `M select only the top subwindow dim W capture() { shared parent token and removal }`(
        fakeTopDimAmount: Double,
        fakeTopRequestsDim: Boolean,
        fakeExpectedLowerDimAmount: Double,
        @Mock mockParentToken: IBinder
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6)
        )
        stubWindowToken(mockFirstWindow, mockParentToken, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL)
        stubWindowToken(
            mockSecondWindow,
            mockParentToken,
            WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            dimBehind = fakeTopRequestsDim
        )
        whenever(mockTraversal.traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeCopiedWindow.copy(dimAmount = fakeTopDimAmount), emptyMap()))
        val fakeRemovedWindow = mockWindowSource.snapshot().copy(windows = listOf(mockFirstWindow), version = 1L)
        whenever(mockWindowSource.isCurrent(fakeRemovedWindow)).thenReturn(true)

        // When
        val result = testedProducer.capture(fakeContext)
        whenever(mockWindowSource.snapshot()).thenReturn(fakeRemovedWindow)
        val removedResult = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount })
            .containsExactly(fakeExpectedLowerDimAmount, fakeTopDimAmount)
        val removedSnapshot = checkNotNull(removedResult) as CapturedNativeSnapshot
        assertThat(removedSnapshot.windows.map { it.dimAmount }).containsExactly(0.6)
    }

    @ParameterizedTest
    @CsvSource("false, 0.6, true", "false, 0.0, false", "true, 0.6, true")
    fun `M share dim ownership and extent W capture() { panel attached below a newer dialog }`(
        fakeNewerDialog: Boolean,
        fakePanelDimAmount: Double,
        fakeHasDimBounds: Boolean,
        @Mock mockApplicationToken: IBinder,
        @Mock mockParentToken: IBinder,
        @Mock mockPanel: View,
        @Mock mockNewerDialog: View
    ) {
        // Given
        val fakeRoot = fakeCopiedWindow.views.first()
        val fakeMain = fakeCopiedWindow.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(100, 100, 100, 100))),
            dimAmount = 0.0
        )
        val fakeDialog = fakeMain.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(0, 0, 300, 300))),
            dimAmount = 0.9
        )
        val fakePanel = fakeMain.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(120, 120, 20, 20))),
            dimAmount = fakePanelDimAmount
        )
        val fakeNewer = fakeMain.copy(dimAmount = 0.3)
        val fakeWindows = if (fakeNewerDialog) {
            listOf(mockFirstWindow, mockSecondWindow, mockNewerDialog, mockPanel)
        } else {
            listOf(mockFirstWindow, mockSecondWindow, mockPanel)
        }
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeRoot.identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = fakeWindows,
            fakeCopiedWindow = fakeMain
        )
        stubWindowToken(
            mockFirstWindow,
            mockApplicationToken,
            WindowManager.LayoutParams.TYPE_BASE_APPLICATION,
            dimBehind = false
        )
        stubWindowToken(mockSecondWindow, mockApplicationToken)
        stubWindowToken(mockNewerDialog, mockApplicationToken)
        stubWindowToken(mockPanel, mockParentToken, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL)
        whenever(mockSecondWindow.windowToken).thenReturn(mockParentToken)
        val fakePanelId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow) + 1L
        whenever(mockViewIdentifierResolver.resolveViewId(mockPanel)).thenReturn(fakePanelId)
        whenever(mockViewIdentifierResolver.resolveViewId(mockNewerDialog)).thenReturn(fakePanelId + 1L)
        whenever(mockTraversal.traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeDialog, emptyMap()))
        whenever(mockTraversal.traverseWindow(eq(mockPanel), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakePanel, emptyMap()))
        whenever(mockTraversal.traverseWindow(eq(mockNewerDialog), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeNewer, emptyMap()))

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        val fakeExpectedOrder = listOf(mockFirstWindow, mockSecondWindow, mockPanel) +
            listOfNotNull(mockNewerDialog.takeIf { fakeNewerDialog })
        val fakeOrder = argumentCaptor<View>()
        verify(
            mockTraversal,
            times(fakeWindows.size)
        ).traverseWindow(fakeOrder.capture(), any(), any(), eq(fakeContext))
        assertThat(fakeOrder.allValues).isEqualTo(fakeExpectedOrder)
        assertThat(snapshot.windows.map { it.dimAmount }).isEqualTo(
            if (fakeNewerDialog) listOf(0.0, 0.0, 0.0, 0.3) else listOf(0.0, 0.0, fakePanelDimAmount)
        )
        assertThat(snapshot.dimBounds).isEqualTo(CapturedBounds(0, 0, 300, 300).takeIf { fakeHasDimBounds })
    }

    @ParameterizedTest
    @MethodSource("subwindowOrders")
    fun `M use native sublayers W capture() { attached family }`(
        fakeFirstType: Int,
        fakeSecondType: Int,
        fakeParentRequestsDim: Boolean,
        fakeExpectedOrder: List<Int>,
        fakeExpectedDims: List<Double>,
        @Mock mockApplicationToken: IBinder,
        @Mock mockParentToken: IBinder,
        @Mock mockThirdWindow: View
    ) {
        // Given
        val fakeRoot = fakeCopiedWindow.views.first()
        val fakeMain = fakeCopiedWindow.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(0, 0, 300, 300))),
            dimAmount = if (fakeParentRequestsDim) 0.9 else 0.0
        )
        val fakeWindows = listOf(mockFirstWindow, mockSecondWindow, mockThirdWindow)
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeRoot.identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = fakeWindows,
            fakeCopiedWindow = fakeMain
        )
        stubWindowToken(
            mockFirstWindow,
            mockApplicationToken,
            WindowManager.LayoutParams.TYPE_BASE_APPLICATION,
            dimBehind = fakeParentRequestsDim
        )
        stubWindowToken(mockSecondWindow, mockParentToken, fakeFirstType)
        stubWindowToken(mockThirdWindow, mockParentToken, fakeSecondType)
        whenever(mockFirstWindow.windowToken).thenReturn(mockParentToken)
        val fakeThirdId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow) + 1L
        whenever(mockViewIdentifierResolver.resolveViewId(mockThirdWindow)).thenReturn(fakeThirdId)
        whenever(mockTraversal.traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeMain.copy(dimAmount = 0.3), emptyMap()))
        whenever(mockTraversal.traverseWindow(eq(mockThirdWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeMain.copy(dimAmount = 0.6), emptyMap()))

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val fakeOrder = argumentCaptor<View>()
        verify(mockTraversal, times(3)).traverseWindow(fakeOrder.capture(), any(), any(), eq(fakeContext))
        assertThat(fakeOrder.allValues).isEqualTo(fakeExpectedOrder.map { fakeWindows[it] })
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).isEqualTo(fakeExpectedDims)
        assertThat(snapshot.dimBounds).isEqualTo(CapturedBounds(0, 0, 300, 300))
    }

    @Test
    fun `M keep unresolved family slots W capture() { native sublayers around an unrelated root }`(
        @Mock mockApplicationToken: IBinder,
        @Mock mockParentToken: IBinder,
        @Mock mockThirdWindow: View
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow, mockThirdWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.3)
        )
        stubWindowToken(mockFirstWindow, mockParentToken, WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL)
        stubWindowToken(mockSecondWindow, mockApplicationToken, dimBehind = false)
        stubWindowToken(mockThirdWindow, mockParentToken, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL)
        val fakeThirdId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow) + 1L
        whenever(mockViewIdentifierResolver.resolveViewId(mockThirdWindow)).thenReturn(fakeThirdId)
        whenever(mockTraversal.traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeCopiedWindow.copy(dimAmount = 0.0), emptyMap()))
        whenever(mockTraversal.traverseWindow(eq(mockThirdWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeCopiedWindow.copy(dimAmount = 0.6), emptyMap()))

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        inOrder(mockTraversal) {
            verify(mockTraversal).traverseWindow(eq(mockThirdWindow), any(), any(), eq(fakeContext))
            verify(mockTraversal).traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext))
            verify(mockTraversal).traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext))
        }
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.0, 0.3)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M preserve dim fallback and viewport owner W capture() { media below mixed-owner windows }`(
        fakeMainFiltered: Boolean,
        @Mock mockApplicationToken: IBinder,
        @Mock mockParentToken: IBinder,
        @Mock mockMedia: View,
        @Mock mockOverlay: View
    ) {
        // Given
        val fakeRoot = fakeCopiedWindow.views.first()
        val fakeMain = fakeCopiedWindow.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(0, 0, 300, 300))),
            dimAmount = 0.0
        )
        val fakeDialog = fakeMain.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(100, 100, 100, 100))),
            dimAmount = 0.6
        )
        val fakeMedia = fakeMain.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(100, 100, 20, 20)))
        )
        val fakeViewportOwners = mutableListOf<View>()
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeRoot.identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow, mockMedia, mockOverlay),
            fakeCopiedWindow = fakeMain,
            resolveViewportSize = {
                fakeViewportOwners += it
                CapturedViewportSize(300, 300)
            }
        )
        stubWindowToken(
            mockFirstWindow,
            mockApplicationToken,
            WindowManager.LayoutParams.TYPE_BASE_APPLICATION,
            dimBehind = false
        )
        stubWindowToken(mockSecondWindow, mockApplicationToken)
        stubWindowToken(
            mockMedia,
            mockParentToken,
            WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA,
            dimBehind = false
        )
        stubWindowToken(mockOverlay, null, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, dimBehind = false)
        whenever(mockFirstWindow.windowToken).thenReturn(mockParentToken)
        val fakeMediaId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow) + 1L
        whenever(mockViewIdentifierResolver.resolveViewId(mockMedia)).thenReturn(fakeMediaId)
        whenever(mockViewIdentifierResolver.resolveViewId(mockOverlay)).thenReturn(fakeMediaId + 1L)
        if (fakeMainFiltered) {
            whenever(mockTraversal.traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext)))
                .thenReturn(WindowCopyResult.Filtered)
        }
        whenever(mockTraversal.traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeDialog, emptyMap()))
        whenever(mockTraversal.traverseWindow(eq(mockMedia), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeMedia, emptyMap()))

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.first().views.first().bounds).isEqualTo(CapturedBounds(100, 100, 20, 20))
        assertThat(snapshot.dimBounds)
            .isEqualTo(if (fakeMainFiltered) CapturedBounds(100, 100, 100, 100) else CapturedBounds(0, 0, 300, 300))
        assertThat(fakeViewportOwners).containsExactly(mockFirstWindow)
    }

    @Test
    fun `M stop before the next parent read W capture() { expiry during attached window lookup }`(
        @Mock mockApplicationToken: IBinder,
        @Mock mockParentToken: IBinder,
        @Mock mockPanel: View
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow, mockPanel),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6)
        )
        stubWindowToken(mockFirstWindow, mockApplicationToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        stubWindowToken(mockSecondWindow, mockApplicationToken)
        stubWindowToken(mockPanel, mockParentToken, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL)
        whenever(mockFirstWindow.windowToken).thenAnswer {
            fakeContext.expire()
            mockParentToken
        }

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        assertThat(result).isNull()
        verify(mockSecondWindow, never()).windowToken
        verifyNoInteractions(mockTraversal)
    }

    @Test
    fun `M suppress lower dim W capture() { top dialog requests zero dim }`(
        @Mock mockApplicationToken: IBinder
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6)
        )
        stubWindowToken(mockFirstWindow, mockApplicationToken)
        stubWindowToken(mockSecondWindow, mockApplicationToken)
        whenever(mockTraversal.traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeCopiedWindow.copy(dimAmount = 0.0), emptyMap()))

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.0)
    }

    @Test
    fun `M retain lower dim W capture() { top window does not dim }`(
        @Mock mockApplicationToken: IBinder
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6)
        )
        stubWindowToken(mockFirstWindow, mockApplicationToken)
        stubWindowToken(mockSecondWindow, mockApplicationToken, dimBehind = false)
        whenever(mockTraversal.traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeCopiedWindow.copy(dimAmount = 0.0), emptyMap()))

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.6, 0.0)
    }

    @Test
    fun `M preserve copied window content W capture()`(@LongForgery fakeTimestamp: Long) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = fakeTimestamp
        )
        whenever(mockTraversal.traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeCopiedWindow, emptyMap()))

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows).containsExactly(fakeCopiedWindow)
    }

    @Test
    fun `M reuse the identity factory W capture() { same RUM view scope }`(
        @Forgery fakeCopiedWindow: CapturedNativeWindow,
        @StringForgery fakeViewId: String,
        @LongForgery(min = 0L) fakeOffset: Long,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val fakeScope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), fakeOffset)
        val testedProducer =
            producer(scope = fakeScope, fakeDeviceTimestampMs = fakeTimestamp, fakeCopiedWindow = fakeCopiedWindow)

        // When
        val firstResult = testedProducer.capture(fakeContext)
        val secondResult = testedProducer.capture(fakeContext)

        // Then
        val first = checkNotNull(firstResult) as CapturedNativeSnapshot
        val second = checkNotNull(secondResult) as CapturedNativeSnapshot
        val fakeIdentities = argumentCaptor<CapturedIdentity>()
        val fakeFactories = argumentCaptor<CapturedIdentityFactory>()
        verify(mockTraversal, times(2)).traverseWindow(
            eq(mockFirstWindow),
            fakeIdentities.capture(),
            fakeFactories.capture(),
            eq(fakeContext)
        )
        assertThat(fakeFactories.secondValue).isSameAs(fakeFactories.firstValue)
        assertThat(first.identityFactory).isSameAs(fakeFactories.firstValue)
        assertThat(second.identityFactory).isSameAs(fakeFactories.secondValue)
        assertThat(fakeIdentities.secondValue).isEqualTo(fakeIdentities.firstValue)
        assertThat(second.windows).isEqualTo(first.windows)
        assertThat(first.scope).isEqualTo(fakeScope.scope)
        assertThat(second.scope).isEqualTo(fakeScope.scope)
        assertThat(first.timestamp).isEqualTo(fakeTimestamp + fakeOffset)
        assertThat(second.timestamp).isEqualTo(first.timestamp)
    }

    @Test
    fun `M start a fresh identity space W capture() { RUM view scope changes }`(
        @Forgery fakeCopiedWindow: CapturedNativeWindow,
        @StringForgery fakeViewId: String,
        @StringForgery fakeOtherViewId: String,
        @LongForgery(min = 0L) fakeOffset: Long,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val fakeFirstScope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), fakeOffset)
        val fakeSecondScope = CapturedRumViewScope(RumViewIdentityScope(fakeOtherViewId), fakeOffset)
        val testedProducer =
            producer(scope = fakeFirstScope, fakeDeviceTimestampMs = fakeTimestamp, fakeCopiedWindow = fakeCopiedWindow)

        // When
        val firstResult = testedProducer.capture(fakeContext)
        whenever(mockScopeProvider.currentScope()).thenReturn(fakeSecondScope)
        val secondResult = testedProducer.capture(fakeContext)

        // Then
        val first = checkNotNull(firstResult) as CapturedNativeSnapshot
        val second = checkNotNull(secondResult) as CapturedNativeSnapshot
        val fakeIdentities = argumentCaptor<CapturedIdentity>()
        val fakeFactories = argumentCaptor<CapturedIdentityFactory>()
        verify(mockTraversal, times(2)).traverseWindow(
            eq(mockFirstWindow),
            fakeIdentities.capture(),
            fakeFactories.capture(),
            eq(fakeContext)
        )
        assertThat(fakeFactories.secondValue).isNotSameAs(fakeFactories.firstValue)
        assertThat(first.identityFactory).isSameAs(fakeFactories.firstValue)
        assertThat(second.identityFactory).isSameAs(fakeFactories.secondValue)
        assertThat(fakeIdentities.firstValue.scope).isEqualTo(fakeFirstScope.scope)
        assertThat(fakeIdentities.secondValue.scope).isEqualTo(fakeSecondScope.scope)
        assertThat(fakeIdentities.secondValue.wireId).isNotEqualTo(fakeIdentities.firstValue.wireId)
        assertThat(first.scope).isEqualTo(fakeFirstScope.scope)
        assertThat(second.scope).isEqualTo(fakeSecondScope.scope)
    }

    @ParameterizedTest
    @CsvSource(
        "true, 0.6, true, 0.0, 300",
        "true, 0.6, true, 0.0, 100",
        "false, 0.6, true, 0.6, 100",
        "true, 0.0, true, 0.0, 100",
        "true, 0.0, false, 0.6, 100"
    )
    fun `M share task dimming W captureAndPrepare() { different Activity tokens and removal }`(
        fakeSameTask: Boolean,
        fakeTopDim: Double,
        fakeTopRequestsDim: Boolean,
        fakeExpectedLowerDim: Double,
        fakeFirstWidth: Long,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockThirdWindow: View
    ) {
        // Given
        val testedProducer = taskProducer(
            mockFirstToken,
            mockSecondToken,
            secondTaskId = if (fakeSameTask) fakeTaskId else fakeTaskId + 1
        )
        val fakeRoot = fakeCopiedWindow.views.first()
        val fakeLower = fakeCopiedWindow.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(0, 0, fakeFirstWidth, 300))),
            dimAmount = 0.0
        )
        val fakeDialog = fakeLower.copy(
            views = listOf(
                fakeRoot.copy(bounds = CapturedBounds(0, 0, if (fakeFirstWidth == 300L) 100 else 300, 300))
            ),
            dimAmount = 0.6
        )
        val fakeTop = fakeLower.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(20, 20, 60, 60))),
            dimAmount = fakeTopDim
        )
        stubWindowToken(mockFirstWindow, mockFirstToken, dimBehind = false)
        stubWindowToken(mockSecondWindow, mockFirstToken)
        stubWindowToken(
            mockThirdWindow,
            mockSecondToken,
            WindowManager.LayoutParams.TYPE_BASE_APPLICATION,
            dimBehind = fakeTopRequestsDim
        )
        whenever(mockSecondWindow.context).thenReturn(mockFirstActivity)
        whenever(mockThirdWindow.context).thenReturn(mockDecorContext)
        val fakeThirdId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow) + 1L
        whenever(mockViewIdentifierResolver.resolveViewId(mockThirdWindow)).thenReturn(fakeThirdId)
        whenever(mockTraversal.traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeLower, emptyMap()))
        whenever(mockTraversal.traverseWindow(eq(mockSecondWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeDialog, emptyMap()))
        whenever(mockTraversal.traverseWindow(eq(mockThirdWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeTop, emptyMap()))
        val fakeInitial = mockWindowSource.snapshot()
        val fakeWithActivity = fakeInitial.copy(windows = fakeInitial.windows + mockThirdWindow, version = 1L)
        val fakeRemoved = fakeInitial.copy(version = 2L)
        whenever(mockWindowSource.snapshot()).thenReturn(fakeWithActivity)
        whenever(mockWindowSource.isCurrent(fakeWithActivity)).thenReturn(true)
        whenever(mockWindowSource.isCurrent(fakeRemoved)).thenReturn(true)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)
        whenever(mockWindowSource.snapshot()).thenReturn(fakeRemoved)
        val removedResult = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, fakeExpectedLowerDim, fakeTopDim)
        assertThat(snapshot.dimBounds).isEqualTo(
            CapturedBounds(0, 0, 300, 300).takeIf { fakeSameTask && (fakeExpectedLowerDim > 0.0 || fakeTopDim > 0.0) }
        )
        val removed = checkNotNull(removedResult) as CapturedNativeSnapshot
        assertThat(removed.windows.map { it.dimAmount }).containsExactly(0.0, 0.6)
        assertThat(removed.dimBounds).isEqualTo(CapturedBounds(0, 0, 300, 300))
    }

    @Test
    fun `M retain separate owners W captureAndPrepare() { Activity context does not own the window token }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken, secondTaskId = fakeTaskId + 1)
        stubWindowToken(mockSecondWindow, mockSecondToken)
        whenever(mockSecondWindow.context).thenReturn(mockFirstActivity)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.6, 0.6)
        assertThat(snapshot.dimBounds).isNull()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M recover task ownership W captureAndPrepare() { invalid or failed task lookup becomes available }`(
        fakeThrows: Boolean,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        var fakeAvailable = false
        whenever(mockSecondActivity.getTaskId()).thenAnswer {
            if (fakeAvailable) {
                fakeTaskId
            } else if (fakeThrows) {
                error("Task service unavailable")
            } else {
                -1
            }
        }

        // When
        val unavailableResult =
            assertDoesNotThrow<CapturedSnapshotInput?> { testedProducer.captureAndPrepare(fakeContext) }
        fakeAvailable = true
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val unavailable = checkNotNull(unavailableResult) as CapturedNativeSnapshot
        assertThat(unavailable.windows.map { it.dimAmount }).containsExactly(0.6, 0.6)
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.6)
    }

    @Test
    fun `M query task IDs once per capture W captureAndPrepare() { later capture and independent producer }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)

        // When
        val first = testedProducer.captureAndPrepare(fakeContext)
        val second = testedProducer.captureAndPrepare(fakeContext)
        val testedIndependentProducer = taskProducer(mockFirstToken, mockSecondToken)
        val independent = testedIndependentProducer.captureAndPrepare(fakeContext)

        // Then
        listOf(first, second, independent).forEach { result ->
            val snapshot = checkNotNull(result) as CapturedNativeSnapshot
            assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.6)
        }
        verify(mockFirstActivity, times(3)).getTaskId()
        verify(mockSecondActivity, times(3)).getTaskId()
    }

    @Test
    fun `M refresh dim ownership W captureAndPrepare() { Activity moves between tasks with unchanged windows }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        val fakeInitial = mockWindowSource.snapshot()
        whenever(mockSecondActivity.getTaskId()).thenReturn(fakeTaskId, fakeTaskId + 1, fakeTaskId)

        // When
        val first = testedProducer.captureAndPrepare(fakeContext)
        val moved = testedProducer.captureAndPrepare(fakeContext)
        val returned = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val firstSnapshot = checkNotNull(first) as CapturedNativeSnapshot
        val movedSnapshot = checkNotNull(moved) as CapturedNativeSnapshot
        val returnedSnapshot = checkNotNull(returned) as CapturedNativeSnapshot
        assertThat(firstSnapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.6)
        assertThat(movedSnapshot.windows.map { it.dimAmount }).containsExactly(0.6, 0.6)
        assertThat(returnedSnapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.6)
        assertThat(firstSnapshot.dimBounds).isEqualTo(fakeCopiedWindow.views.first().bounds)
        assertThat(movedSnapshot.dimBounds).isNull()
        val fakeRootBounds = fakeCopiedWindow.views.first().bounds
        val fakeFullscreenBounds = CapturedBounds(
            0,
            0,
            fakeRootBounds.x + fakeRootBounds.width,
            fakeRootBounds.y + fakeRootBounds.height
        )
        assertThat(movedSnapshot.windows.map { it.dimBounds })
            .containsExactly(fakeFullscreenBounds, fakeFullscreenBounds)
        assertThat(returnedSnapshot.dimBounds).isEqualTo(firstSnapshot.dimBounds)
        assertThat(mockWindowSource.snapshot()).isSameAs(fakeInitial)
    }

    @Test
    fun `M resolve a child task through its parent W captureAndPrepare() { child has no Activity context }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockParentToken: IBinder,
        @Mock mockChild: View
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        stubWindowToken(
            mockFirstWindow,
            mockFirstToken,
            WindowManager.LayoutParams.TYPE_BASE_APPLICATION,
            dimBehind = false
        )
        whenever(mockFirstWindow.windowToken).thenReturn(mockParentToken)
        whenever(mockTraversal.traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeCopiedWindow.copy(dimAmount = 0.0), emptyMap()))
        stubWindowToken(mockChild, mockParentToken, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL)
        whenever(mockChild.context).thenReturn(mockApplicationContext)
        val fakeChildId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow) + 1L
        whenever(mockViewIdentifierResolver.resolveViewId(mockChild)).thenReturn(fakeChildId)
        whenever(mockTraversal.traverseWindow(eq(mockChild), any(), any(), eq(fakeContext)))
            .thenReturn(WindowCopyResult.Present(fakeCopiedWindow.copy(dimAmount = 0.6), emptyMap()))
        val fakeInitial = mockWindowSource.snapshot()
        val fakeWithChild = fakeInitial.copy(windows = fakeInitial.windows + mockChild)
        whenever(mockWindowSource.snapshot()).thenReturn(fakeWithChild)
        whenever(mockWindowSource.isCurrent(fakeWithChild)).thenReturn(true)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.0, 0.6)
    }

    @Test
    fun `M discard task lookup W captureAndPrepare() { deadline passes during the task query }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        whenever(mockFirstActivity.getTaskId()).thenAnswer {
            fakeContext.expire()
            fakeTaskId
        }

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        assertThat(result).isNull()
        verify(mockSecondActivity, never()).getTaskId()
        verify(mockWindowSource).publishTouchPrivacy(any(), any(), any(), any(), any())
    }

    @Test
    fun `M stop before service lookup W captureAndPrepare() { deadline passes while unwrapping the decor context }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        whenever(mockDecorContext.baseContext).thenAnswer {
            fakeContext.expire()
            mockApplicationContext
        }

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        assertThat(result).isNull()
        verify(mockDecorContext, never()).getSystemService(Context.LAYOUT_INFLATER_SERVICE)
        verify(mockSecondActivity, never()).getTaskId()
        verify(mockFirstActivity, never()).getTaskId()
        verify(mockWindowSource, never()).publishTouchPrivacy(any(), any(), any(), any(), any())
    }

    @ParameterizedTest
    @CsvSource(
        "true, true, true, 0.0, 0.6, false",
        "true, true, true, 0.3, 0.6, false",
        "true, true, false, 0.0, 0.6, false",
        "true, false, true, 0.0, 0.6, false",
        "true, false, false, 0.0, 0.0, false",
        "true, false, false, 0.3, 0.0, true",
        "false, true, true, 0.0, 0.0, false"
    )
    fun `M retain Activity dim ownership W captureAndPrepare() { potentially embedded windows }`(
        fakeIsAtLeastS: Boolean,
        fakeFirstMultiWindow: Boolean,
        fakeSecondMultiWindow: Boolean,
        fakeTopDim: Double,
        fakeExpectedLowerDim: Double,
        fakeHasTaskBounds: Boolean,
        @Mock mockBuildSdkVersionProvider: BuildSdkVersionProvider,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockFirstDialog: View,
        @Mock mockSecondDialog: View
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastS).thenReturn(fakeIsAtLeastS)
        whenever(mockBuildSdkVersionProvider.isAtLeastN).thenReturn(true)
        whenever(mockFirstActivity.isInMultiWindowMode()).thenReturn(fakeFirstMultiWindow)
        whenever(mockSecondActivity.isInMultiWindowMode()).thenReturn(fakeSecondMultiWindow)
        val testedProducer = taskProducer(
            mockFirstToken,
            mockSecondToken,
            buildSdkVersionProvider = mockBuildSdkVersionProvider
        )
        val fakeRoot = fakeCopiedWindow.views.first()
        val fakeLeft = fakeCopiedWindow.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(0, 0, 300, 300))),
            dimAmount = 0.0
        )
        val fakeRight = fakeLeft.copy(views = listOf(fakeRoot.copy(bounds = CapturedBounds(300, 0, 300, 300))))
        val fakeDialog = fakeLeft.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(100, 100, 100, 100))),
            dimAmount = 0.6
        )
        val fakeTop = fakeRight.copy(
            views = listOf(fakeRoot.copy(bounds = CapturedBounds(400, 100, 100, 100))),
            dimAmount = fakeTopDim
        )
        val fakeCopies = mapOf(
            mockFirstWindow to fakeLeft,
            mockSecondWindow to fakeRight,
            mockFirstDialog to fakeDialog,
            mockSecondDialog to fakeTop
        )
        stubWindowToken(
            mockFirstWindow,
            mockFirstToken,
            WindowManager.LayoutParams.TYPE_BASE_APPLICATION,
            dimBehind = false
        )
        stubWindowToken(
            mockSecondWindow,
            mockSecondToken,
            WindowManager.LayoutParams.TYPE_BASE_APPLICATION,
            dimBehind = false
        )
        stubWindowToken(mockFirstDialog, mockFirstToken)
        stubWindowToken(mockSecondDialog, mockSecondToken)
        whenever(mockFirstDialog.context).thenReturn(mockFirstActivity)
        whenever(mockSecondDialog.context).thenReturn(mockDecorContext)
        val fakeFirstDialogId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow) + 1L
        whenever(mockViewIdentifierResolver.resolveViewId(mockFirstDialog)).thenReturn(fakeFirstDialogId)
        whenever(mockViewIdentifierResolver.resolveViewId(mockSecondDialog)).thenReturn(fakeFirstDialogId + 1L)
        fakeCopies.forEach { (window, copy) ->
            whenever(mockTraversal.traverseWindow(eq(window), any(), any(), eq(fakeContext))).thenAnswer { invocation ->
                val fakeCopiedRoot = copy.views.first().copy(identity = invocation.getArgument<CapturedIdentity>(1))
                WindowCopyResult.Present(copy.copy(views = listOf(fakeCopiedRoot)), emptyMap())
            }
        }
        val fakeWindows = mockWindowSource.snapshot().copy(windows = fakeCopies.keys.toList())
        whenever(mockWindowSource.snapshot()).thenReturn(fakeWindows)
        whenever(mockWindowSource.isCurrent(fakeWindows)).thenReturn(true)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result) as CapturedNativeSnapshot
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.0, fakeExpectedLowerDim, fakeTopDim)
        assertThat(snapshot.dimBounds).isEqualTo(CapturedBounds(0, 0, 600, 300).takeIf { fakeHasTaskBounds })
        val fakeLowerBounds = if (fakeHasTaskBounds) CapturedBounds(0, 0, 600, 300) else fakeLeft.views.first().bounds
        val fakeUpperBounds = if (fakeHasTaskBounds) CapturedBounds(0, 0, 600, 300) else fakeRight.views.first().bounds
        assertThat(snapshot.windows.map { it.dimBounds }).containsExactly(
            null,
            null,
            fakeLowerBounds.takeIf { fakeExpectedLowerDim > 0.0 },
            fakeUpperBounds.takeIf { fakeTopDim > 0.0 }
        )
        if (fakeIsAtLeastS && fakeFirstMultiWindow && fakeSecondMultiWindow) {
            verify(mockFirstActivity, never()).getTaskId()
            verify(mockSecondActivity, never()).getTaskId()
        } else if (!fakeIsAtLeastS) {
            verify(mockFirstActivity).isInMultiWindowMode()
            verify(mockSecondActivity).isInMultiWindowMode()
        }
    }

    @Test
    fun `M refresh dim ownership W captureAndPrepare() { Activity enters and leaves multi-window }`(
        @Mock mockBuildSdkVersionProvider: BuildSdkVersionProvider,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastS).thenReturn(true)
        whenever(mockBuildSdkVersionProvider.isAtLeastN).thenReturn(true)
        val testedProducer = taskProducer(
            mockFirstToken,
            mockSecondToken,
            buildSdkVersionProvider = mockBuildSdkVersionProvider
        )
        whenever(mockSecondActivity.isInMultiWindowMode()).thenReturn(false, true, false)

        // When
        val first = testedProducer.captureAndPrepare(fakeContext)
        val embedded = testedProducer.captureAndPrepare(fakeContext)
        val restored = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val firstSnapshot = checkNotNull(first) as CapturedNativeSnapshot
        val embeddedSnapshot = checkNotNull(embedded) as CapturedNativeSnapshot
        val restoredSnapshot = checkNotNull(restored) as CapturedNativeSnapshot
        assertThat(firstSnapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.6)
        assertThat(embeddedSnapshot.windows.map { it.dimAmount }).containsExactly(0.6, 0.6)
        assertThat(embeddedSnapshot.dimBounds).isNull()
        assertThat(restoredSnapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.6)
        assertThat(restoredSnapshot.dimBounds).isEqualTo(firstSnapshot.dimBounds)
    }

    @Test
    fun `M stop before Task lookup W captureAndPrepare() { deadline passes during multi-window check }`(
        @Mock mockBuildSdkVersionProvider: BuildSdkVersionProvider,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastS).thenReturn(true)
        whenever(mockBuildSdkVersionProvider.isAtLeastN).thenReturn(true)
        val testedProducer = taskProducer(
            mockFirstToken,
            mockSecondToken,
            buildSdkVersionProvider = mockBuildSdkVersionProvider
        )
        whenever(mockSecondActivity.isInMultiWindowMode()).thenAnswer {
            fakeContext.expire()
            false
        }

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        assertThat(result).isNull()
        verify(mockFirstActivity, never()).getTaskId()
        verify(mockSecondActivity, never()).getTaskId()
        verify(mockWindowSource, never()).publishTouchPrivacy(any(), any(), any(), any(), any())
    }

    @Test
    fun `M defer Binder queries W capture() + prepareForConstruction() { same Task }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)

        // When
        val captured = testedProducer.capture(fakeContext)

        // Then
        val snapshot = checkNotNull(captured) as CapturedNativeSnapshot
        verify(mockFirstActivity, never()).getTaskId()
        verify(mockSecondActivity, never()).getTaskId()

        // When
        val prepared = snapshot.prepareForConstruction(fakeContext)

        // Then
        assertThat(checkNotNull(prepared).windows.map { it.dimAmount }).containsExactly(0.0, 0.6)
        verify(mockFirstActivity).getTaskId()
        verify(mockSecondActivity).getTaskId()
    }

    @ParameterizedTest
    @CsvSource(
        "0.0,same-task", "0.3,same-task",
        "0.0,separate-tasks", "0.3,separate-tasks",
        "0.0,unknown-foreground", "0.0,unknown-background", "0.0,both-resumed", "0.0,unknown-task",
        "0.0,foreground-pane", "0.0,background-pane", "0.0,legacy-pane",
        "0.0,closing-background", "0.3,closing-background", "0.0,closing-foreground"
    )
    fun `M preserve Activity stacking W captureAndPrepare() { lower Activity dialog added last }`(
        fakeTopDim: Double,
        fakeScene: String,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockBuildSdkVersionProvider: BuildSdkVersionProvider,
        @Mock mockWindowManager: WindowManager,
        @Mock mockMetrics: WindowMetrics
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastR).thenReturn(true)
        whenever(mockBuildSdkVersionProvider.isAtLeastS).thenReturn(fakeScene != "legacy-pane")
        whenever(mockBuildSdkVersionProvider.isAtLeastN).thenReturn(true)
        val fakeSameTask = fakeScene == "same-task"
        val testedProducer = taskProducer(
            mockFirstToken,
            mockSecondToken,
            secondTaskId = if (fakeSameTask) fakeTaskId else fakeTaskId + 1,
            buildSdkVersionProvider = mockBuildSdkVersionProvider
        )
        if (fakeScene == "unknown-task") whenever(mockFirstActivity.getTaskId()).thenReturn(-1)
        whenever(mockFirstActivity.isFinishing).thenReturn(fakeScene == "closing-foreground")
        whenever(mockSecondActivity.isFinishing).thenReturn(fakeScene == "closing-background")
        whenever(mockFirstActivity.isInMultiWindowMode())
            .thenReturn(fakeScene == "foreground-pane" || fakeScene == "legacy-pane")
        whenever(mockSecondActivity.isInMultiWindowMode()).thenReturn(fakeScene == "background-pane")
        stubWindowToken(mockFirstWindow, mockFirstToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        stubWindowToken(mockSecondWindow, mockSecondToken)
        whenever(mockWindowSource.recordedActivityResumeState(mockFirstActivity))
            .thenReturn(if (fakeScene == "unknown-foreground") null else true)
        whenever(mockWindowSource.recordedActivityResumeState(mockSecondActivity))
            .thenReturn(if (fakeScene == "unknown-background") null else fakeScene == "both-resumed")
        whenever(mockSecondActivity.windowManager).thenReturn(mockWindowManager)
        whenever(mockWindowManager.maximumWindowMetrics).thenReturn(mockMetrics)
        whenever(mockWindowManager.currentWindowMetrics).thenReturn(mockMetrics)
        whenever(mockMetrics.bounds).thenReturn(Rect(0, 0, 1000, 1800))
        whenever(mockTraversal.traverseWindow(any(), any(), any(), eq(fakeContext))).thenAnswer {
            val fakeForeground = it.getArgument<View>(0) === mockFirstWindow
            val fakeRoot = fakeCopiedWindow.views.first().copy(
                identity = it.getArgument(1),
                bounds = if (fakeForeground) CapturedBounds(200, 200, 200, 200) else CapturedBounds(0, 0, 100, 100)
            )
            WindowCopyResult.Present(
                fakeCopiedWindow.copy(
                    views = listOf(fakeRoot),
                    screenDensity = 1f,
                    dimAmount = if (fakeForeground) fakeTopDim else 0.6
                ),
                emptyMap()
            )
        }
        val fakeFirstId = mockViewIdentifierResolver.resolveViewId(mockFirstWindow).toString()
        val fakeSecondId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow).toString()
        val fakeKnownStack = fakeSameTask || fakeScene == "separate-tasks"

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result)
        val fakeExpectedOrder = if (fakeKnownStack) {
            listOf(fakeSecondId, fakeFirstId)
        } else {
            listOf(
                fakeFirstId,
                fakeSecondId
            )
        }
        assertThat(snapshot.windows.map { it.views.first().identity.localId }).isEqualTo(fakeExpectedOrder)
        val fakeExpectedDims = when {
            fakeSameTask -> listOf(0.0, fakeTopDim)
            fakeKnownStack -> listOf(0.6, fakeTopDim)
            else -> listOf(fakeTopDim, 0.6)
        }
        assertThat(snapshot.windows.map { it.dimAmount }).isEqualTo(fakeExpectedDims)
        if (fakeScene == "separate-tasks") {
            assertThat(snapshot.windows.first().dimBounds).isEqualTo(CapturedBounds(0, 0, 1000, 1800))
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M keep overlays above Activity dimming W captureAndPrepare() { lower Task dialog added last }`(
        fakeAttachedMedia: Boolean,
        @Mock mockForegroundToken: IBinder,
        @Mock mockLowerToken: IBinder,
        @Mock mockOverlayWindowToken: IBinder,
        @Mock mockOverlay: View,
        @Mock mockMedia: View,
        @Mock mockSdk: BuildSdkVersionProvider,
        @Mock mockWindowManager: WindowManager,
        @Mock mockMetrics: WindowMetrics
    ) {
        // Given
        whenever(mockSdk.isAtLeastN).thenReturn(true)
        whenever(mockSdk.isAtLeastO).thenReturn(true)
        whenever(mockSdk.isAtLeastR).thenReturn(true)
        whenever(mockSdk.isAtLeastS).thenReturn(true)
        val testedProducer = taskProducer(
            mockForegroundToken,
            mockLowerToken,
            secondTaskId = fakeTaskId + 1,
            buildSdkVersionProvider = mockSdk
        )
        stubWindowToken(mockFirstWindow, mockForegroundToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        stubWindowToken(mockSecondWindow, mockLowerToken, dimBehind = false)
        stubWindowToken(mockOverlay, null, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, dimBehind = false)
        whenever(mockOverlay.windowToken).thenReturn(mockOverlayWindowToken)
        stubWindowToken(
            mockMedia,
            mockOverlayWindowToken,
            WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA,
            dimBehind = false
        )
        val fakeOverlayRoots = if (fakeAttachedMedia) listOf(mockOverlay, mockMedia) else listOf(mockOverlay)
        val fakeWindows = mockWindowSource.snapshot().copy(
            windows = listOf(mockFirstWindow) + fakeOverlayRoots + mockSecondWindow
        )
        whenever(mockWindowSource.snapshot()).thenReturn(fakeWindows)
        whenever(mockWindowSource.isCurrent(fakeWindows)).thenReturn(true)
        whenever(mockWindowSource.recordedActivityResumeState(mockFirstActivity)).thenReturn(true)
        whenever(mockWindowSource.recordedActivityResumeState(mockSecondActivity)).thenReturn(false)
        whenever(mockFirstActivity.windowManager).thenReturn(mockWindowManager)
        whenever(mockWindowManager.maximumWindowMetrics).thenReturn(mockMetrics)
        whenever(mockMetrics.bounds).thenReturn(Rect(0, 0, 1000, 1800))
        val fakeForegroundId = mockViewIdentifierResolver.resolveViewId(mockFirstWindow)
        val fakeLowerId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow)
        val fakeOverlayId = fakeForegroundId + 2L
        val fakeMediaId = fakeForegroundId + 3L
        whenever(mockViewIdentifierResolver.resolveViewId(mockOverlay)).thenReturn(fakeOverlayId)
        whenever(mockViewIdentifierResolver.resolveViewId(mockMedia)).thenReturn(fakeMediaId)
        whenever(mockTraversal.traverseWindow(any(), any(), any(), eq(fakeContext))).thenAnswer {
            val fakeView = it.getArgument<View>(0)
            val fakeBounds = when (fakeView) {
                mockFirstWindow -> CapturedBounds(200, 200, 200, 200)
                mockSecondWindow -> CapturedBounds(0, 0, 100, 100)
                else -> CapturedBounds(600, 600, 100, 200)
            }
            val fakeRoot = fakeCopiedWindow.views.first().copy(identity = it.getArgument(1), bounds = fakeBounds)
            WindowCopyResult.Present(
                fakeCopiedWindow.copy(
                    views = listOf(fakeRoot),
                    screenDensity = 1f,
                    dimAmount = if (fakeView === mockFirstWindow) 0.6 else 0.0
                ),
                emptyMap()
            )
        }

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result)
        val fakePaintOrder = if (fakeAttachedMedia) {
            listOf(fakeLowerId, fakeForegroundId, fakeMediaId, fakeOverlayId)
        } else {
            listOf(fakeLowerId, fakeForegroundId, fakeOverlayId)
        }
        assertThat(snapshot.windows.map { it.views.first().identity.localId })
            .isEqualTo(fakePaintOrder.map { it.toString() })
        assertThat(snapshot.windows.single { it.dimAmount > 0.0 }.dimBounds)
            .isEqualTo(CapturedBounds(0, 0, 1000, 1800))
    }

    @Test
    fun `M keep resumed Activity below closing Activity W captureAndPrepare() { lower Task dialog added last }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockClosingToken: IBinder,
        @Mock mockClosingWindow: View,
        @Mock mockClosingActivity: Activity,
        @Mock mockClosingActivityWindow: Window
    ) {
        // Given
        val testedProducer = interveningWindowProducer(mockFirstToken, mockSecondToken, mockClosingWindow)
        stubWindowToken(mockClosingWindow, mockClosingToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        stubActivityTask(mockClosingActivity, mockClosingActivityWindow, mockClosingToken, fakeTaskId + 2)
        whenever(mockClosingWindow.context).thenReturn(mockClosingActivity)
        whenever(mockClosingActivity.isFinishing).thenReturn(true)
        whenever(mockWindowSource.recordedActivityResumeState(mockClosingActivity)).thenReturn(false)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result)
        assertThat(snapshot.windows.map { it.views.first().identity.localId }).containsExactly(
            mockViewIdentifierResolver.resolveViewId(mockSecondWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockFirstWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockClosingWindow).toString()
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M keep resumed Activity below system window W captureAndPrepare() { lower Task dialog added last }`(
        fakeToast: Boolean,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockSystemWindow: View,
        @Mock mockSdk: BuildSdkVersionProvider
    ) {
        // Given
        whenever(mockSdk.isAtLeastN).thenReturn(fakeToast)
        whenever(mockSdk.isAtLeastO).thenReturn(fakeToast)
        val testedProducer = interveningWindowProducer(
            mockFirstToken,
            mockSecondToken,
            mockSystemWindow,
            buildSdkVersionProvider = mockSdk
        )

        @Suppress("DEPRECATION")
        val fakeSystemType = if (fakeToast) {
            WindowManager.LayoutParams.TYPE_TOAST
        } else {
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        stubWindowToken(mockSystemWindow, null, fakeSystemType, dimBehind = false)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result)
        assertThat(snapshot.windows.map { it.views.first().identity.localId }).containsExactly(
            mockViewIdentifierResolver.resolveViewId(mockSecondWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockFirstWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockSystemWindow).toString()
        )
    }

    @Test
    fun `M preserve unknown Activity order W captureAndPrepare() { lower Task dialog added last }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockUnknownToken: IBinder,
        @Mock mockUnknownWindow: View,
        @Mock mockUnknownActivity: Activity,
        @Mock mockUnknownActivityWindow: Window
    ) {
        // Given
        val testedProducer = interveningWindowProducer(mockFirstToken, mockSecondToken, mockUnknownWindow)
        stubWindowToken(mockUnknownWindow, mockUnknownToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        stubActivityTask(mockUnknownActivity, mockUnknownActivityWindow, mockUnknownToken, fakeTaskId + 2)
        whenever(mockUnknownWindow.context).thenReturn(mockUnknownActivity)
        whenever(mockWindowSource.recordedActivityResumeState(mockUnknownActivity)).thenReturn(null)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result)
        assertThat(snapshot.windows.map { it.views.first().identity.localId }).containsExactly(
            mockViewIdentifierResolver.resolveViewId(mockSecondWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockFirstWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockUnknownWindow).toString()
        )
    }

    @Test
    fun `M preserve discovery fallback W captureAndPrepare() { resume state unknown }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        whenever(mockWindowSource.recordedActivityResumeState(mockFirstActivity)).thenReturn(null)
        whenever(mockWindowSource.recordedActivityResumeState(mockSecondActivity)).thenReturn(null)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result)
        assertThat(snapshot.windows.map { it.views.first().identity.localId }).containsExactly(
            mockViewIdentifierResolver.resolveViewId(mockFirstWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockSecondWindow).toString()
        )
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.6, 0.6)
    }

    @ParameterizedTest
    @CsvSource("true,null", "null,true", "false,null", "null,false", nullValues = ["null"])
    fun `M retain dimming across Activities W captureAndPrepare() { mixed known and unknown resume state }`(
        fakeFirstResumed: Boolean?,
        fakeSecondResumed: Boolean?,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        whenever(mockWindowSource.recordedActivityResumeState(mockFirstActivity)).thenReturn(fakeFirstResumed)
        whenever(mockWindowSource.recordedActivityResumeState(mockSecondActivity)).thenReturn(fakeSecondResumed)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        assertThat(checkNotNull(result).windows.map { it.dimAmount }).containsExactly(0.6, 0.6)
    }

    @Test
    fun `M deduplicate same-token dimming W captureAndPrepare() { resume state unknown }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockThirdWindow: View
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        stubWindowToken(mockFirstWindow, mockFirstToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        stubWindowToken(mockSecondWindow, mockFirstToken)
        stubWindowToken(mockThirdWindow, mockSecondToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        whenever(mockSecondWindow.context).thenReturn(mockFirstActivity)
        whenever(mockThirdWindow.context).thenReturn(mockDecorContext)
        whenever(mockWindowSource.recordedActivityResumeState(mockFirstActivity)).thenReturn(null)
        whenever(mockWindowSource.recordedActivityResumeState(mockSecondActivity)).thenReturn(null)
        val fakeThirdId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow) + 1L
        whenever(mockViewIdentifierResolver.resolveViewId(mockThirdWindow)).thenReturn(fakeThirdId)
        val fakeWindows = mockWindowSource.snapshot().copy(
            windows = listOf(mockFirstWindow, mockSecondWindow, mockThirdWindow)
        )
        whenever(mockWindowSource.snapshot()).thenReturn(fakeWindows)
        whenever(mockWindowSource.isCurrent(fakeWindows)).thenReturn(true)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        val snapshot = checkNotNull(result)
        assertThat(snapshot.windows.map { it.views.first().identity.localId }).containsExactly(
            mockViewIdentifierResolver.resolveViewId(mockFirstWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockSecondWindow).toString(),
            fakeThirdId.toString()
        )
        assertThat(snapshot.windows.map { it.dimAmount }).containsExactly(0.0, 0.6, 0.6)
    }

    @ParameterizedTest
    @CsvSource("RESUMED,true", "STARTED,false", "DESTROYED,false")
    fun `M use confirmed lifecycle W captureAndPrepare() { registered after resume }`(
        fakeState: Lifecycle.State,
        fakeResumed: Boolean,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        stubActivityTask(mockLifecycleActivity, mockFirstActivityWindow, mockFirstToken, fakeTaskId)
        whenever(mockFirstWindow.context).thenReturn(mockLifecycleActivity)
        whenever(mockWindowSource.recordedActivityResumeState(mockLifecycleActivity)).thenReturn(null)
        whenever(mockWindowSource.recordedActivityResumeState(mockSecondActivity)).thenReturn(false)
        whenever(mockLifecycleActivity.lifecycle).thenReturn(mockLifecycle)
        whenever(mockLifecycle.currentState).thenReturn(fakeState)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        assertThat(checkNotNull(result).windows.map { it.dimAmount })
            .containsExactly(0.0, 0.6)
        val fakeForeground = if (fakeResumed) mockFirstWindow else mockSecondWindow
        assertThat(result.windows.last().views.first().identity.localId)
            .isEqualTo(mockViewIdentifierResolver.resolveViewId(fakeForeground).toString())
    }

    @Test
    fun `M respect observed pause W captureAndPrepare() { LifecycleOwner still reports resumed }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        stubActivityTask(mockLifecycleActivity, mockFirstActivityWindow, mockFirstToken, fakeTaskId)
        whenever(mockFirstWindow.context).thenReturn(mockLifecycleActivity)
        whenever(mockWindowSource.recordedActivityResumeState(mockLifecycleActivity)).thenReturn(false)
        whenever(mockLifecycleActivity.lifecycle).thenReturn(mockLifecycle)
        whenever(mockLifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        assertThat(checkNotNull(result).windows.last().views.first().identity.localId)
            .isEqualTo(mockViewIdentifierResolver.resolveViewId(mockSecondWindow).toString())
        verifyNoInteractions(mockLifecycle)
    }

    @Test
    fun `M retain fallback W captureAndPrepare() { host LifecycleOwner fails }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockFailure: IllegalStateException
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        stubActivityTask(mockLifecycleActivity, mockFirstActivityWindow, mockFirstToken, fakeTaskId)
        whenever(mockFirstWindow.context).thenReturn(mockLifecycleActivity)
        whenever(mockWindowSource.recordedActivityResumeState(mockLifecycleActivity)).thenReturn(null)
        whenever(mockLifecycleActivity.lifecycle).thenThrow(mockFailure)

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        assertThat(checkNotNull(result).windows.map { it.dimAmount }).containsExactly(0.6, 0.6)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            "Unable to read Activity lifecycle state for window ordering",
            throwable = mockFailure,
            onlyOnce = true
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M discard stale metadata W prepareForConstruction() { expired or reordered after UI copy }`(
        fakeExpired: Boolean,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        val fakeCaptured = testedProducer.capture(fakeContext) as CapturedNativeSnapshot
        if (fakeExpired) fakeContext.expire() else whenever(mockWindowSource.isCurrentVersion(any())).thenReturn(false)

        // When
        val result = fakeCaptured.prepareForConstruction(fakeContext)

        // Then
        assertThat(result).isNull()
        verify(mockFirstActivity, never()).getTaskId()
        verify(mockSecondActivity, never()).getTaskId()
    }

    @Test
    fun `M discard stale Task results W captureAndPrepare() { Activity reordered during Binder query }`(
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder
    ) {
        // Given
        val testedProducer = taskProducer(mockFirstToken, mockSecondToken)
        whenever(mockFirstActivity.getTaskId()).thenAnswer {
            whenever(mockWindowSource.isCurrentVersion(any())).thenReturn(false)
            fakeTaskId
        }

        // When
        val result = testedProducer.captureAndPrepare(fakeContext)

        // Then
        assertThat(result).isNull()
        verify(mockSecondActivity, never()).getTaskId()
    }

    @ParameterizedTest
    @CsvSource(
        "false,false,ready",
        "true,false,ready",
        "false,true,ready",
        "true,true,ready",
        "false,false,failed",
        "false,false,expired",
        "false,false,stale",
        "false,false,match-parent",
        "false,false,unknown-root",
        "false,false,clipped-x",
        "false,false,clipped-y",
        "false,false,clipped-horizontal-margin",
        "false,false,clipped-vertical-margin",
        "false,true,clipped-x",
        "false,true,clipped-y",
        "false,true,clipped-horizontal-margin",
        "false,true,clipped-vertical-margin",
        "false,false,inset-fitted",
        "false,true,inset-fitted",
        "false,true,resized-before",
        "false,true,locale-before",
        "false,false,resized-during",
        "true,true,resized-during",
        "false,false,resized-failed",
        "true,true,api-30",
        "true,true,resized-api-30",
        "false,false,equivalent",
        "false,true,not-dimming"
    )
    fun `M resolve optional native container bounds W capture() + prepareForConstruction() { constrained Activity }`(
        fakeMultiWindow: Boolean,
        fakeSingleWindow: Boolean,
        fakeQueryState: String,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockBuildSdkVersionProvider: BuildSdkVersionProvider,
        @Mock mockWindowManager: WindowManager,
        @Mock mockMetrics: WindowMetrics,
        @Mock mockInsetParameters: WindowManager.LayoutParams
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastR).thenReturn(true)
        whenever(mockBuildSdkVersionProvider.isAtLeastS).thenReturn(!fakeQueryState.endsWith("api-30"))
        whenever(mockBuildSdkVersionProvider.isAtLeastN).thenReturn(true)
        val testedProducer = taskProducer(
            mockFirstToken,
            mockSecondToken,
            secondTaskId = fakeTaskId + 1,
            buildSdkVersionProvider = mockBuildSdkVersionProvider
        )
        whenever(mockSecondActivity.isInMultiWindowMode()).thenReturn(fakeMultiWindow)
        whenever(mockSecondActivity.windowManager).thenReturn(mockWindowManager)
        whenever(mockWindowManager.maximumWindowMetrics).thenReturn(mockMetrics)
        whenever(mockWindowManager.currentWindowMetrics).thenReturn(mockMetrics)
        val fakeExpected = if (fakeMultiWindow) CapturedBounds(300, 0, 300, 900) else CapturedBounds(0, 0, 1000, 1800)
        whenever(mockMetrics.bounds).thenAnswer {
            when (fakeQueryState) {
                "failed" -> error("Display service unavailable")
                "resized-during", "resized-api-30" ->
                    fakeSecondConfiguration.orientation =
                        Configuration.ORIENTATION_LANDSCAPE
                "resized-failed" -> {
                    fakeSecondConfiguration.orientation = Configuration.ORIENTATION_LANDSCAPE
                    error("Display service unavailable")
                }
                "expired" -> fakeContext.expire()
                "stale" -> whenever(mockWindowSource.isCurrentVersion(any())).thenReturn(false)
            }
            val fakeMetricBounds = if (fakeQueryState.startsWith("resized-")) {
                if (fakeMultiWindow) CapturedBounds(0, 0, 900, 300) else CapturedBounds(0, 0, 1800, 1000)
            } else {
                fakeExpected
            }
            Rect(
                fakeMetricBounds.x.toInt() * 2,
                fakeMetricBounds.y.toInt() * 2,
                (fakeMetricBounds.x + fakeMetricBounds.width).toInt() * 2,
                (fakeMetricBounds.y + fakeMetricBounds.height).toInt() * 2
            )
        }
        stubWindowToken(mockFirstWindow, mockFirstToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        stubWindowToken(mockSecondWindow, mockSecondToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        val fakeClipped = fakeQueryState.startsWith("clipped-") || fakeQueryState == "inset-fitted"
        if (fakeQueryState == "inset-fitted") {
            stubWindowToken(
                mockSecondWindow,
                mockSecondToken,
                WindowManager.LayoutParams.TYPE_BASE_APPLICATION,
                parameters = mockInsetParameters
            )
            whenever(mockInsetParameters.fitInsetsTypes).thenReturn(1)
            whenever(mockInsetParameters.fitInsetsSides).thenReturn(WindowInsets.Side.TOP)
        }
        whenever(mockSecondActivityWindow.isFloating).thenReturn(!fakeClipped)
        if (fakeQueryState == "unknown-root") {
            stubWindowToken(mockFirstWindow, mockSecondToken, WindowManager.LayoutParams.TYPE_APPLICATION)
            whenever(mockFirstWindow.context).thenReturn(mockApplicationContext)
        }
        (mockSecondWindow.layoutParams as WindowManager.LayoutParams).apply {
            if (fakeQueryState != "match-parent" && !fakeClipped) {
                width = WindowManager.LayoutParams.WRAP_CONTENT
                height = WindowManager.LayoutParams.WRAP_CONTENT
            }
            gravity = Gravity.LEFT or Gravity.TOP or Gravity.CLIP_HORIZONTAL or Gravity.CLIP_VERTICAL
            when (fakeQueryState) {
                "clipped-x" -> x = 200
                "clipped-y" -> y = 360
                "clipped-horizontal-margin" -> horizontalMargin = 0.1f
                "clipped-vertical-margin" -> verticalMargin = 0.1f
            }
        }
        whenever(mockTraversal.traverseWindow(any(), any(), any(), any())).thenAnswer {
            val fakeBounds = if (it.getArgument<View>(0) === mockFirstWindow) {
                if (fakeQueryState == "unknown-root") {
                    CapturedBounds(350, 300, 200, 200)
                } else {
                    CapturedBounds(0, 0, 1000, 1800)
                }
            } else {
                when (fakeQueryState) {
                    "inset-fitted" -> CapturedBounds(0, 100, 1000, 1700)
                    "clipped-x", "clipped-horizontal-margin" -> CapturedBounds(100, 0, 900, 1800)
                    "clipped-y", "clipped-vertical-margin" -> CapturedBounds(0, 180, 1000, 1620)
                    else -> CapturedBounds(400, 300, 100, 200)
                }
            }
            val fakeRoot = fakeCopiedWindow.views.first().copy(identity = it.getArgument(1), bounds = fakeBounds)
            val fakeDimAmount = if (fakeQueryState == "not-dimming" ||
                (it.getArgument<View>(0) === mockFirstWindow && fakeQueryState != "unknown-root")
            ) {
                0.0
            } else {
                0.6
            }
            WindowCopyResult.Present(
                fakeCopiedWindow.copy(views = listOf(fakeRoot), screenDensity = 2f, dimAmount = fakeDimAmount),
                emptyMap()
            )
        }

        if (fakeSingleWindow) {
            val fakeWindows = mockWindowSource.snapshot().copy(windows = listOf(mockSecondWindow))
            whenever(mockWindowSource.snapshot()).thenReturn(fakeWindows)
            whenever(mockWindowSource.isCurrent(fakeWindows)).thenReturn(true)
        }

        // When
        val copied = testedProducer.capture(fakeContext) as CapturedNativeSnapshot
        verify(mockWindowManager, never()).maximumWindowMetrics
        verify(mockWindowManager, never()).currentWindowMetrics
        when (fakeQueryState) {
            "resized-before" -> fakeSecondConfiguration.orientation = Configuration.ORIENTATION_LANDSCAPE
            "locale-before" -> fakeSecondConfiguration.setLocale(Locale.FRANCE)
            "equivalent" -> whenever(mockSecondResources.configuration)
                .thenReturn(Configuration(fakeSecondConfiguration))
        }
        val prepared = copied.prepareForConstruction(fakeContext)
        val refreshed = if (fakeQueryState == "resized-before") {
            val fakeFreshContext = CaptureGenerationContext(2L, 0L, Long.MAX_VALUE / 2, CaptureTimeProvider { 0L })
            testedProducer.captureAndPrepare(fakeFreshContext)
        } else {
            null
        }

        // Then
        val fakeInvalidated = fakeQueryState.startsWith("resized-") || fakeQueryState == "locale-before"
        assertThat(fakeContext.requiresRecapture).isEqualTo(fakeInvalidated)
        if (fakeInvalidated || fakeQueryState == "expired" || fakeQueryState == "stale") {
            assertThat(prepared).isNull()
            if (fakeQueryState == "resized-before") {
                assertThat(checkNotNull(refreshed).windows.last().dimBounds).isEqualTo(CapturedBounds(0, 0, 1800, 1000))
            }
        } else if (fakeQueryState == "not-dimming") {
            assertThat(checkNotNull(prepared).windows.last().dimAmount).isZero()
            verify(mockSecondActivity, never()).resources
            verify(mockSecondActivity, never()).getTaskId()
        } else {
            val fakeBounds = if (fakeQueryState == "failed") CapturedBounds(400, 300, 100, 200) else fakeExpected
            assertThat(checkNotNull(prepared).windows.last().dimBounds).isEqualTo(fakeBounds)
        }
        verify(mockFirstActivity, never()).windowManager
        if (fakeQueryState == "not-dimming" || fakeQueryState == "locale-before") {
            verifyNoInteractions(mockWindowManager, mockMetrics)
            return
        }
        if (fakeMultiWindow) {
            verify(mockWindowManager).currentWindowMetrics
        } else {
            verify(mockWindowManager).maximumWindowMetrics
        }
    }

    @ParameterizedTest
    @CsvSource("23,false", "30,false", "23,true", "30,true")
    @Suppress("DEPRECATION") // Both legacy metric implementations read display state independently of Resources.
    fun `M retain copied fullscreen extent W capture() + prepareForConstruction() { display changes before Resources }`(
        fakeApiLevel: Int,
        fakeRootBeyondViewport: Boolean,
        @Mock mockFirstToken: IBinder,
        @Mock mockSecondToken: IBinder,
        @Mock mockBuildSdkVersionProvider: BuildSdkVersionProvider,
        @Mock mockWindowManager: WindowManager,
        @Mock mockDisplay: Display,
        @Mock mockMetrics: WindowMetrics
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastR).thenReturn(fakeApiLevel >= 30)
        whenever(mockBuildSdkVersionProvider.isAtLeastN).thenReturn(fakeApiLevel >= 24)
        val testedProducer = taskProducer(
            mockFirstToken,
            mockSecondToken,
            secondTaskId = fakeTaskId + 1,
            buildSdkVersionProvider = mockBuildSdkVersionProvider,
            viewportSize = CapturedViewportSize(1000, 1800)
        )
        (mockSecondWindow.layoutParams as WindowManager.LayoutParams).apply {
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
        }
        whenever(mockSecondActivity.windowManager).thenReturn(mockWindowManager)
        whenever(mockWindowManager.defaultDisplay).thenReturn(mockDisplay)
        whenever(mockWindowManager.maximumWindowMetrics).thenReturn(mockMetrics)
        whenever(mockMetrics.bounds).thenReturn(Rect(0, 0, 1800, 1000))
        doAnswer { call ->
            call.getArgument<Point>(0).apply {
                x = 1800
                y = 1000
            }
            Unit
        }.whenever(mockDisplay).getRealSize(any())
        whenever(mockTraversal.traverseWindow(any(), any(), any(), eq(fakeContext))).thenAnswer {
            val fakeFirst = it.getArgument<View>(0) === mockFirstWindow
            val fakeBounds = if (fakeFirst && fakeRootBeyondViewport) {
                CapturedBounds(0, 0, 1100, 1900)
            } else {
                CapturedBounds(400, 300, 100, 200)
            }
            val fakeRoot = fakeCopiedWindow.views.first().copy(identity = it.getArgument(1), bounds = fakeBounds)
            WindowCopyResult.Present(
                fakeCopiedWindow.copy(
                    views = listOf(fakeRoot),
                    screenDensity = 1f,
                    dimAmount = if (fakeFirst) 0.0 else 0.6
                ),
                emptyMap()
            )
        }

        // When
        val copied = testedProducer.capture(fakeContext) as CapturedNativeSnapshot
        val prepared = copied.prepareForConstruction(fakeContext)

        // Then
        val fakeExpected = if (fakeRootBeyondViewport) {
            CapturedBounds(0, 0, 1100, 1900)
        } else {
            CapturedBounds(0, 0, 1000, 1800)
        }
        assertThat(checkNotNull(prepared).windows.last().dimBounds).isEqualTo(fakeExpected)
        verifyNoInteractions(mockWindowManager, mockDisplay, mockMetrics)
        verify(mockSecondActivity, never()).windowManager
    }

    private fun AndroidCapturedSnapshotProducer.captureAndPrepare(
        context: CaptureGenerationContext
    ): CapturedNativeSnapshot? = (capture(context) as? CapturedNativeSnapshot)?.prepareForConstruction(context)

    private fun stubWindowToken(
        window: View,
        token: IBinder?,
        type: Int = WindowManager.LayoutParams.TYPE_APPLICATION,
        dimBehind: Boolean = true,
        parameters: WindowManager.LayoutParams = WindowManager.LayoutParams()
    ) {
        val fakeParameters = parameters.apply {
            this.type = type
            this.token = token
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.MATCH_PARENT
            flags = if (dimBehind) WindowManager.LayoutParams.FLAG_DIM_BEHIND else 0
        }
        whenever(window.layoutParams).thenReturn(fakeParameters)
    }

    private fun interveningWindowProducer(
        firstToken: IBinder,
        secondToken: IBinder,
        interveningWindow: View,
        buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT
    ): AndroidCapturedSnapshotProducer {
        val testedProducer = taskProducer(
            firstToken,
            secondToken,
            secondTaskId = fakeTaskId + 1,
            buildSdkVersionProvider = buildSdkVersionProvider
        )
        stubWindowToken(mockFirstWindow, firstToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        stubWindowToken(mockSecondWindow, secondToken)
        whenever(mockWindowSource.recordedActivityResumeState(mockFirstActivity)).thenReturn(true)
        whenever(mockWindowSource.recordedActivityResumeState(mockSecondActivity)).thenReturn(false)
        val fakeWindows = mockWindowSource.snapshot().copy(
            windows = listOf(mockFirstWindow, interveningWindow, mockSecondWindow)
        )
        whenever(mockWindowSource.snapshot()).thenReturn(fakeWindows)
        whenever(mockWindowSource.isCurrent(fakeWindows)).thenReturn(true)
        val fakeInterveningId = mockViewIdentifierResolver.resolveViewId(mockSecondWindow) + 1L
        whenever(mockViewIdentifierResolver.resolveViewId(interveningWindow)).thenReturn(fakeInterveningId)
        return testedProducer
    }

    private fun taskProducer(
        firstToken: IBinder,
        secondToken: IBinder,
        secondTaskId: Int = fakeTaskId,
        buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT,
        viewportSize: CapturedViewportSize = CapturedViewportSize(0, 0)
    ): AndroidCapturedSnapshotProducer {
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = 0L,
            windows = listOf(mockFirstWindow, mockSecondWindow),
            fakeCopiedWindow = fakeCopiedWindow.copy(dimAmount = 0.6),
            buildSdkVersionProvider = buildSdkVersionProvider,
            resolveViewportSize = { viewportSize }
        )
        whenever(mockWindowSource.recordedActivityResumeState(mockFirstActivity)).thenReturn(false)
        whenever(mockWindowSource.recordedActivityResumeState(mockSecondActivity)).thenReturn(true)
        stubWindowToken(mockFirstWindow, firstToken)
        stubWindowToken(mockSecondWindow, secondToken, WindowManager.LayoutParams.TYPE_BASE_APPLICATION)
        stubActivityTask(mockFirstActivity, mockFirstActivityWindow, firstToken, fakeTaskId)
        stubActivityTask(mockSecondActivity, mockSecondActivityWindow, secondToken, secondTaskId)
        whenever(mockFirstWindow.context).thenReturn(mockFirstActivity)
        whenever(mockSecondWindow.context).thenReturn(mockDecorContext)
        whenever(mockDecorContext.baseContext).thenReturn(mockApplicationContext)
        whenever(mockDecorContext.getSystemService(Context.LAYOUT_INFLATER_SERVICE)).thenReturn(mockLayoutInflater)
        whenever(mockLayoutInflater.context).thenReturn(mockSecondActivity)
        return testedProducer
    }

    private fun stubActivityTask(activity: Activity, window: Window, token: IBinder, taskId: Int) {
        val mockResources = if (activity === mockFirstActivity) mockFirstResources else mockSecondResources
        whenever(activity.resources).thenReturn(mockResources)
        val fakeAttributes = WindowManager.LayoutParams().apply { this.token = token }
        whenever(activity.window).thenReturn(window)
        whenever(window.attributes).thenReturn(fakeAttributes)
        whenever(activity.getTaskId()).thenReturn(taskId)
    }

    private fun producer(
        scope: CapturedRumViewScope?,
        fakeDeviceTimestampMs: Long,
        windows: List<View> = listOf(mockFirstWindow),
        resolveViewportSize: (View) -> CapturedViewportSize = { CapturedViewportSize(0L, 0L) },
        fakeCopiedWindow: CapturedNativeWindow = this.fakeCopiedWindow,
        buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT
    ): AndroidCapturedSnapshotProducer {
        val fakeWindows = ActiveWindowSource.Snapshot(windows, 0L, 0L, 0L)
        whenever(mockWindowSource.snapshot()).thenReturn(fakeWindows)
        whenever(mockWindowSource.isCurrent(fakeWindows)).thenReturn(true)
        whenever(mockWindowSource.isCurrentVersion(any())).thenReturn(true)
        whenever(mockScopeProvider.currentScope()).thenReturn(scope)
        whenever(mockTimeProvider.getDeviceTimestampMillis()).thenReturn(fakeDeviceTimestampMs)
        whenever(mockTraversal.traverseWindow(any(), any(), any(), eq(fakeContext)))
            .thenAnswer { invocation ->
                val fakeRoot = fakeCopiedWindow.views.first().copy(
                    identity = invocation.getArgument<CapturedIdentity>(1),
                    parentIndex = -1
                )
                WindowCopyResult.Present(fakeCopiedWindow.copy(views = listOf(fakeRoot)), emptyMap())
            }
        doAnswer { invocation ->
            invocation.getArgument<() -> Unit>(4).invoke()
            Unit
        }.whenever(mockWindowSource).publishTouchPrivacy(any(), any(), any(), any(), any())
        return AndroidCapturedSnapshotProducer(
            windowSource = mockWindowSource,
            scopeProvider = mockScopeProvider,
            timeProvider = mockTimeProvider,
            traversal = mockTraversal,
            touchPrivacyManager = mockTouchPrivacyManager,
            viewIdentifierResolver = mockViewIdentifierResolver,
            isMainThreadWindow = { true },
            resolveViewportSize = resolveViewportSize,
            buildSdkVersionProvider = buildSdkVersionProvider,
            internalLogger = mockInternalLogger
        )
    }

    companion object {
        @JvmStatic
        fun subwindowOrders(): List<Arguments> = listOf(
            Arguments.of(
                WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                false,
                listOf(0, 2, 1),
                listOf(0.0, 0.0, 0.3)
            ),
            Arguments.of(
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG,
                false,
                listOf(0, 1, 2),
                listOf(0.0, 0.0, 0.6)
            ),
            Arguments.of(
                WindowManager.LayoutParams.FIRST_SUB_WINDOW + 5,
                WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL,
                false,
                listOf(0, 2, 1),
                listOf(0.0, 0.0, 0.3)
            ),
            Arguments.of(
                WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA,
                WindowManager.LayoutParams.FIRST_SUB_WINDOW + 4,
                false,
                listOf(1, 2, 0),
                listOf(0.0, 0.6, 0.0)
            ),
            Arguments.of(
                WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA,
                WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA,
                false,
                listOf(2, 1, 0),
                listOf(0.0, 0.3, 0.0)
            ),
            Arguments.of(
                WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA,
                WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA,
                true,
                listOf(2, 1, 0),
                listOf(0.0, 0.0, 0.9)
            )
        )
    }
}
