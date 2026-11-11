/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Point
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.sessionreplay.R
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.TouchPrivacyManager
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class, ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class WindowTouchPrivacyReaderTest {
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M discard partial permissions W read() { live privacy pass exhausts budget }`(fakeOverrunInChild: Boolean) {
        // Given
        val mockRoot: ViewGroup = mock()
        val mockChild: View = mock()
        for (view in listOf(mockRoot, mockChild)) {
            view.stub {
                on { isShown } doReturn true
                on { width } doReturn 100
                on { height } doReturn 100
            }
        }
        whenever(mockRoot.childCount).thenReturn(1)
        whenever(mockRoot.getChildAt(0)).thenReturn(mockChild)
        var fakeNowNs = 0L
        val fakeExpensiveView = if (fakeOverrunInChild) mockChild else mockRoot
        whenever(fakeExpensiveView.getTag(R.id.datadog_touch_privacy)).thenAnswer {
            fakeNowNs = 8L
            TouchPrivacy.SHOW.name
        }
        val testedReader = WindowTouchPrivacyReader(
            timeProvider = CaptureTimeProvider { fakeNowNs },
            budgetNs = 8L,
            isMainThreadWindow = { true }
        )

        // When
        val result = testedReader.read(mockRoot)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M deny privacy W read() { custom view repeatedly throws during refresh }`() {
        // Given
        val mockInternalLogger: InternalLogger = mock()
        val fakeFailure = IllegalStateException("custom view")
        val mockRoot: View = mock {
            on { isShown } doReturn true
            on { width } doReturn 100
            on { height } doReturn 100
            on { getTag(R.id.datadog_touch_privacy) } doThrow fakeFailure
        }
        val testedReader = WindowTouchPrivacyReader(
            timeProvider = CaptureTimeProvider { 0L },
            internalLogger = mockInternalLogger,
            isMainThreadWindow = { true }
        )

        // When
        val firstResult = testedReader.read(mockRoot)
        val secondResult = testedReader.read(mockRoot)

        // Then
        assertThat(firstResult).isNull()
        assertThat(secondResult).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.TELEMETRY,
            "Unable to refresh composition touch privacy",
            fakeFailure,
            onlyOnce = true,
            mode = times(2)
        )
    }

    @ParameterizedTest
    @EnumSource(TouchPrivacy::class)
    fun `M apply touch overrides to padded bounds W read() { view has padding }`(fakeTouchPrivacy: TouchPrivacy) {
        // Given
        val mockRoot: View = mock()
        whenever(mockRoot.isShown).thenReturn(true)
        whenever(mockRoot.width).thenReturn(80)
        whenever(mockRoot.height).thenReturn(60)
        whenever(mockRoot.paddingLeft).thenReturn(5)
        whenever(mockRoot.paddingTop).thenReturn(10)
        whenever(mockRoot.paddingRight).thenReturn(15)
        whenever(mockRoot.paddingBottom).thenReturn(20)
        whenever(mockRoot.getTag(R.id.datadog_touch_privacy)).thenReturn(fakeTouchPrivacy.name)
        stubFullyVisible(mockRoot, width = 80, height = 60)
        doAnswer {
            val location = it.getArgument<IntArray>(0)
            location[0] = 100
            location[1] = 200
            null
        }.whenever(mockRoot).getLocationOnScreen(any())
        val fakeGlobalPrivacy = if (fakeTouchPrivacy == TouchPrivacy.HIDE) TouchPrivacy.SHOW else TouchPrivacy.HIDE
        val testedManager = TouchPrivacyManager(fakeGlobalPrivacy)
        val testedReader = WindowTouchPrivacyReader(
            timeProvider = CaptureTimeProvider { 0L },
            isMainThreadWindow = { true }
        )

        // When
        val areas = testedReader.read(mockRoot).orEmpty()

        // Then
        assertThat(areas).containsExactlyEntriesOf(mapOf(Rect(95, 190, 195, 280) to fakeTouchPrivacy))
        val paddedMarginPoints = listOf(pointAt(97, 230), pointAt(140, 195), pointAt(190, 230), pointAt(140, 270))
        paddedMarginPoints.forEach { point ->
            assertThat(testedManager.shouldRecordTouch(point, areas))
                .describedAs("touch inside padded bounds at %s", point)
                .isEqualTo(fakeTouchPrivacy == TouchPrivacy.SHOW)
        }
        val outsidePoints = listOf(pointAt(94, 230), pointAt(140, 189), pointAt(195, 230), pointAt(140, 280))
        outsidePoints.forEach { point ->
            assertThat(testedManager.shouldRecordTouch(point, areas))
                .describedAs("touch outside padded bounds at %s", point)
                .isEqualTo(fakeGlobalPrivacy == TouchPrivacy.SHOW)
        }
    }

    @ParameterizedTest
    @CsvSource("SHOW, 95, 190, 155, 280", "HIDE, 95, 190, 195, 280")
    fun `M pad only the visible SHOW area W read() { view is partly clipped }`(
        fakeTouchPrivacy: TouchPrivacy,
        fakeLeft: Int,
        fakeTop: Int,
        fakeRight: Int,
        fakeBottom: Int
    ) {
        // Given: an 80x60 view at (100, 200) whose ancestors leave only its left 40px visible.
        val mockRoot: View = mock()
        whenever(mockRoot.isShown).thenReturn(true)
        whenever(mockRoot.width).thenReturn(80)
        whenever(mockRoot.height).thenReturn(60)
        whenever(mockRoot.paddingLeft).thenReturn(5)
        whenever(mockRoot.paddingTop).thenReturn(10)
        whenever(mockRoot.paddingRight).thenReturn(15)
        whenever(mockRoot.paddingBottom).thenReturn(20)
        whenever(mockRoot.getTag(R.id.datadog_touch_privacy)).thenReturn(fakeTouchPrivacy.name)
        stubFullyVisible(mockRoot, width = 40, height = 60)
        doAnswer {
            val location = it.getArgument<IntArray>(0)
            location[0] = 100
            location[1] = 200
            null
        }.whenever(mockRoot).getLocationOnScreen(any())
        val testedReader = WindowTouchPrivacyReader(
            timeProvider = CaptureTimeProvider { 0L },
            isMainThreadWindow = { true }
        )

        // When
        val areas = testedReader.read(mockRoot)

        // Then
        assertThat(areas).containsExactlyEntriesOf(
            mapOf(Rect(fakeLeft, fakeTop, fakeRight, fakeBottom) to fakeTouchPrivacy)
        )
    }

    private fun stubFullyVisible(view: View, width: Int, height: Int) {
        whenever(view.rootView).thenReturn(view)
        whenever(view.getGlobalVisibleRect(any())).thenAnswer {
            it.getArgument<Rect>(0).set(0, 0, width, height)
            true
        }
    }

    // Android's JVM test jar stubs Point constructors, so initialize the coordinates explicitly.
    private fun pointAt(x: Int, y: Int): Point = Point().apply {
        this.x = x
        this.y = y
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M refresh Compose privacy after capture or redraw W read()`(
        fakeHidden: Boolean,
        @StringForgery fakeScopeId: String
    ) {
        // Given
        val mockRoot: View = mock {
            on { isShown } doReturn true
            on { width } doReturn 100
            on { height } doReturn 100
        }
        stubFullyVisible(mockRoot, width = 100, height = 100)
        val fakeArea = Rect(10, 20, 40, 60)
        val fakePrivacy = if (fakeHidden) TouchPrivacy.HIDE else TouchPrivacy.SHOW
        val testedReader = WindowTouchPrivacyReader(
            timeProvider = CaptureTimeProvider { 0L },
            isMainThreadWindow = { true },
            readCompositionTouchPrivacy = { _, shouldContinue ->
                if (shouldContinue()) mapOf(fakeArea to fakePrivacy) else null
            }
        )
        val windows =
            ActiveWindowSource(readTouchPrivacy = { view ->
                testedReader.read(view)
            }, refreshTouchPrivacyAfterCapture = fakeHidden)
        windows.update(listOf(mockRoot))
        val fakeScope = RumViewIdentityScope(fakeScopeId)
        windows.publishTouchPrivacy(windows.snapshot(), listOf(mockRoot), fakeScope) {}
        if (!fakeHidden) windows.onDraw(mockRoot)

        // When
        val result = windows.currentTouchOverrideAreas(mockRoot, fakeScope)

        // Then
        assertThat(result).containsEntry(fakeArea, fakePrivacy)
    }

    @Test
    fun `M deny touches W read() { Compose refresh exceeds budget }`() {
        // Given
        val mockRoot = composeHost()
        var fakeNow = 0L
        var fakeContinueAfterExpiry: Boolean? = null
        val testedReader = WindowTouchPrivacyReader(
            timeProvider = CaptureTimeProvider { fakeNow },
            budgetNs = 100L,
            isMainThreadWindow = { true },
            readCompositionTouchPrivacy = { _, shouldContinue ->
                fakeNow = 100L
                fakeContinueAfterExpiry = shouldContinue()
                emptyMap()
            }
        )

        // When
        val result = testedReader.read(mockRoot)

        // Then
        assertThat(result).isNull()
        assertThat(fakeContinueAfterExpiry).isFalse()
    }

    @Test
    fun `M hide the whole host W read() { Compose semantics read fails }`() {
        // Given
        val testedReader = compositionReader { _, _ -> null }

        // When
        val result = testedReader.read(composeHost())

        // Then: capture and live refresh both hide the host instead of denying every touch.
        assertThat(result).isEqualTo(mapOf(Rect(0, 0, 100, 100) to TouchPrivacy.HIDE))
    }

    @Test
    fun `M add nothing W read() { Compose host has no overrides }`() {
        // Given
        val testedReader = compositionReader { _, _ -> emptyMap() }

        // When
        val result = testedReader.read(composeHost())

        // Then
        assertThat(result).isEmpty()
    }

    @Test
    fun `M keep reported overrides W read() { untransformed Compose host }`() {
        // Given
        val fakeArea = Rect(10, 20, 30, 40)
        val testedReader = compositionReader { _, _ -> mapOf(fakeArea to TouchPrivacy.HIDE) }

        // When
        val result = testedReader.read(composeHost())

        // Then
        assertThat(result).isEqualTo(mapOf(fakeArea to TouchPrivacy.HIDE))
    }

    @Test
    fun `M read semantics once W read() { parent is the same Compose host }`() {
        // Given
        val mockChild = composeHost()
        val mockHost: ViewGroup = mock {
            on { isShown } doReturn true
            on { width } doReturn 100
            on { height } doReturn 100
            on { childCount } doReturn 1
            on { getChildAt(0) } doReturn mockChild
        }
        whenever(mockChild.parent).thenReturn(mockHost)
        val readViews = mutableListOf<View>()
        val testedReader = compositionReader(isComposeHost = { it === mockHost }) { view, _ ->
            readViews += view
            emptyMap()
        }

        // When
        testedReader.read(mockHost)

        // Then
        assertThat(readViews).containsExactly(mockHost)
    }

    private fun compositionReader(
        isComposeHost: (View) -> Boolean = { false },
        readCompositionTouchPrivacy: (View, () -> Boolean) -> Map<Rect, TouchPrivacy>?
    ) = WindowTouchPrivacyReader(
        timeProvider = CaptureTimeProvider { 0L },
        isMainThreadWindow = { true },
        readCompositionTouchPrivacy = readCompositionTouchPrivacy,
        isComposeHost = isComposeHost
    )

    @Test
    fun `M deny touch scope W currentTouchPrivacyScope() { visual fallback cannot establish Compose privacy }`(
        @StringForgery fakeScopeId: String
    ) {
        // Given
        val root: View = mock()
        val windows = ActiveWindowSource(readTouchPrivacy = { null }, refreshTouchPrivacyAfterCapture = true)
        windows.update(listOf(root))
        val scope = RumViewIdentityScope(fakeScopeId)
        windows.publishTouchPrivacy(windows.snapshot(), listOf(root), scope) {}

        // When
        val result = windows.currentTouchPrivacyScope(root, scope)

        // Then
        assertThat(result).isNull()
    }

    private fun composeHost(): View = mock {
        on { isShown } doReturn true
        on { width } doReturn 100
        on { height } doReturn 100
    }
}
