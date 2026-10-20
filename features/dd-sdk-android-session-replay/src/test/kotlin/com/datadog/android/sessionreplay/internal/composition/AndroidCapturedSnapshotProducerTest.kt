/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.view.View
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentityKind
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframeKind
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.TouchPrivacyManager
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedEmbeddedContentMapper
import com.datadog.android.sessionreplay.utils.ViewIdentifierResolver
import fr.xgouchet.elmyr.annotation.Forgery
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
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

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

    private lateinit var fakeCopiedWindow: CapturedNativeWindow
    private lateinit var fakeContext: CaptureGenerationContext

    @BeforeEach
    fun `set up`(
        @LongForgery(min = 1L) fakeViewIdSeed: Long,
        @Forgery fakeWindow: CapturedNativeWindow
    ) {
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
        whenever(mockTraversal.traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext), isNull()))
            .thenReturn(WindowCopyResult.Filtered)

        // When
        val snapshot = testedProducer.capture(fakeContext)

        // Then
        assertThat(snapshot).isNull()
        verify(mockTraversal).traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext), isNull())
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
    fun `M preserve copied window content W capture()`(@LongForgery fakeTimestamp: Long) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeCopiedWindow.views.first().identity.scope, 0L),
            fakeDeviceTimestampMs = fakeTimestamp
        )
        whenever(mockTraversal.traverseWindow(eq(mockFirstWindow), any(), any(), eq(fakeContext), isNull()))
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
            eq(fakeContext),
            isNull()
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
            eq(fakeContext),
            isNull()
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

    @Test
    fun `M forward the RUM view URL into the traversal W capture { heatmap resolver configured }`(
        @StringForgery fakeViewId: String,
        @StringForgery fakeViewUrl: String,
        @LongForgery(min = 0L) fakeOffset: Long,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val testedProducer = producer(
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), fakeOffset, fakeViewUrl),
            fakeDeviceTimestampMs = fakeTimestamp
        )

        // When
        testedProducer.capture(fakeContext)

        // Then
        verify(mockTraversal).traverseWindow(
            eq(mockFirstWindow),
            any(),
            any(),
            eq(fakeContext),
            eq(fakeViewUrl)
        )
    }

    @Test
    fun `M retain hidden embedded wireframes W capture { copy completes }`(
        @StringForgery fakeSlotId: String,
        @LongForgery fakeTimestamp: Long,
        @Mock mockEmbeddedContentMapper: CapturedEmbeddedContentMapper
    ) {
        // Given
        val fakeIdentity = fakeCopiedWindow.views.first().identity.copy(
            kind = CapturedIdentityKind.WIREFRAME,
            wireframeKind = CapturedWireframeKind.EMBEDDED_CONTENT
        )
        val fakeHidden = CapturedWireframe.EmbeddedContent(
            fakeIdentity,
            CapturedBounds(0, 0, 0, 0),
            slotId = fakeSlotId,
            isVisible = false
        )
        whenever(mockEmbeddedContentMapper.finishCapture()).thenReturn(listOf(fakeHidden))
        val testedProducer = producer(
            scope = CapturedRumViewScope(fakeIdentity.scope, 0L),
            fakeDeviceTimestampMs = fakeTimestamp,
            embeddedContentMapper = mockEmbeddedContentMapper
        )

        // When
        val result = testedProducer.capture(fakeContext)

        // Then
        assertThat((checkNotNull(result) as CapturedNativeSnapshot).hiddenEmbeddedWireframes)
            .containsExactly(fakeHidden)
        verify(mockEmbeddedContentMapper).beginCapture(fakeIdentity.scope)
        verify(mockEmbeddedContentMapper).finishCapture()
    }

    private fun producer(
        scope: CapturedRumViewScope?,
        fakeDeviceTimestampMs: Long,
        windows: List<View> = listOf(mockFirstWindow),
        resolveViewportSize: (View) -> CapturedViewportSize = { CapturedViewportSize(0L, 0L) },
        fakeCopiedWindow: CapturedNativeWindow = this.fakeCopiedWindow,
        embeddedContentMapper: CapturedEmbeddedContentMapper? = null
    ): AndroidCapturedSnapshotProducer {
        val fakeWindows = ActiveWindowSource.Snapshot(windows, 0L, 0L, 0L)
        whenever(mockWindowSource.snapshot()).thenReturn(fakeWindows)
        whenever(mockWindowSource.isCurrent(fakeWindows)).thenReturn(true)
        whenever(mockScopeProvider.currentScope()).thenReturn(scope)
        whenever(mockTimeProvider.getDeviceTimestampMillis()).thenReturn(fakeDeviceTimestampMs)
        whenever(mockTraversal.traverseWindow(any(), any(), any(), eq(fakeContext), anyOrNull()))
            .thenAnswer { invocation ->
                val fakeRoot = fakeCopiedWindow.views.first().copy(
                    identity = invocation.getArgument<CapturedIdentity>(1),
                    parentIndex = -1
                )
                WindowCopyResult.Present(fakeCopiedWindow.copy(views = listOf(fakeRoot)), emptyMap())
            }
        doAnswer { invocation ->
            invocation.getArgument<() -> Unit>(5).invoke()
            Unit
        }.whenever(mockWindowSource).publishTouchPrivacy(any(), any(), any(), any(), any(), any())
        return AndroidCapturedSnapshotProducer(
            windowSource = mockWindowSource,
            scopeProvider = mockScopeProvider,
            timeProvider = mockTimeProvider,
            traversal = mockTraversal,
            touchPrivacyManager = mockTouchPrivacyManager,
            viewIdentifierResolver = mockViewIdentifierResolver,
            isMainThreadWindow = { true },
            resolveViewportSize = resolveViewportSize,
            embeddedContentMapper = embeddedContentMapper
        )
    }
}
