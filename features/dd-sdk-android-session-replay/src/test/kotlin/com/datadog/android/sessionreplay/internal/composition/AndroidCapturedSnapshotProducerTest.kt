/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.content.res.Resources
import android.util.DisplayMetrics
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.TouchPrivacyManager
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedBackgroundShapeStyleResolver
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMapperTypeWrapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedTextViewMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewGroupFallbackMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapperRegistry
import com.datadog.android.sessionreplay.internal.recorder.ViewUtilsInternal
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.ViewBoundsResolver
import com.datadog.android.sessionreplay.utils.ViewIdentifierResolver
import fr.xgouchet.elmyr.annotation.FloatForgery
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
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class AndroidCapturedSnapshotProducerTest {

    private val mockViewBoundsResolver: ViewBoundsResolver = mock()
    private val mockViewIdentifierResolver: ViewIdentifierResolver = mock()
    private val mockTouchPrivacyManager: TouchPrivacyManager = mock()

    @Mock lateinit var mockIdentityWindowSource: ActiveWindowSource

    @Mock lateinit var mockIdentityScopeProvider: RumViewScopeProvider

    @Mock lateinit var mockIdentityTimeProvider: TimeProvider

    @Mock lateinit var mockIdentityTraversal: AndroidWindowTraversal

    @Mock lateinit var mockIdentityRoot: View
    private lateinit var nextViewId: AtomicLong
    private lateinit var fakeContext: CaptureGenerationContext
    private var fakeDensity: Float = 1f

    @BeforeEach
    fun `set up`(
        @LongForgery(min = 1L, max = 1_000_000L) fakeViewIdSeed: Long,
        @FloatForgery(min = 0.75f, max = 4f) fakeDensityForgery: Float
    ) {
        nextViewId = AtomicLong(fakeViewIdSeed)
        fakeDensity = fakeDensityForgery
        fakeContext = CaptureGenerationContext(
            id = 1L,
            startedAtNs = 0L,
            deadlineNs = Long.MAX_VALUE / 2,
            timeProvider = CaptureTimeProvider { 0L }
        )
    }

    private fun mockWindow(fakeBounds: GlobalBounds): ViewGroup {
        val fakeMetrics = DisplayMetrics().apply { density = fakeDensity }
        val mockResources: Resources = mock { on { displayMetrics } doReturn fakeMetrics }
        val mockView: ViewGroup = mock {
            on { isShown } doReturn true
            on { width } doReturn fakeBounds.width.toInt()
            on { height } doReturn fakeBounds.height.toInt()
            on { getTag(any()) } doReturn null
            on { childCount } doReturn 0
            on { resources } doReturn mockResources
        }
        whenever(mockViewIdentifierResolver.resolveViewId(mockView)).thenReturn(nextViewId.getAndIncrement())
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockView, fakeDensity)).thenReturn(fakeBounds)
        return mockView
    }

    private fun traversal() = AndroidWindowTraversal(
        mapperRegistry = CapturedViewMapperRegistry(
            mappers = listOf(
                CapturedMapperTypeWrapper(
                    TextView::class.java,
                    CapturedTextViewMapper(
                        backgroundShapeStyleResolver = CapturedBackgroundShapeStyleResolver(mock()),
                        internalLogger = mock()
                    )
                )
            ),
            fallbackMapper = CapturedViewGroupFallbackMapper(
                backgroundShapeStyleResolver = CapturedBackgroundShapeStyleResolver(mock())
            ),
            internalLogger = mock()
        ),
        internalLogger = mock(),
        textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
        viewIdentifierResolver = mockViewIdentifierResolver,
        viewBoundsResolver = mockViewBoundsResolver,
        viewUtilsInternal = ViewUtilsInternal()
    )

    /** These trees are tiny and the deadline is generous, so every capture must complete in one slice. */
    private fun CapturedSnapshotInput?.doneValue(): CapturedFullSnapshot? =
        when (val input = this) {
            null -> null
            is CapturedFullSnapshot -> input
            is CapturedNativeSnapshot -> CapturedNativeSnapshotBuilder().build(input, fakeContext)
        }

    private fun producer(
        windows: List<View>,
        scope: CapturedRumViewScope?,
        fakeDeviceTimestampMs: Long,
        resolveViewportSize: (View) -> CapturedViewportSize = { CapturedViewportSize(0L, 0L) }
    ): AndroidCapturedSnapshotProducer {
        val windowSource = ActiveWindowSource(refreshTouchPrivacyAfterCapture = false).apply { update(windows) }
        val mockTimeProvider: TimeProvider = mock()
        whenever(mockTimeProvider.getDeviceTimestampMillis()).thenReturn(fakeDeviceTimestampMs)
        return AndroidCapturedSnapshotProducer(
            windowSource = windowSource,
            scopeProvider = RumViewScopeProvider { scope },
            timeProvider = mockTimeProvider,
            traversal = traversal(),
            touchPrivacyManager = mockTouchPrivacyManager,
            viewIdentifierResolver = mockViewIdentifierResolver,
            isMainThreadWindow = { true },
            resolveViewportSize = resolveViewportSize
        )
    }

    @Test
    fun `M return null W capture { no active RUM view }`(
        @Forgery fakeBounds: GlobalBounds,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val testedProducer = producer(
            windows = listOf(mockWindow(fakeBounds)),
            scope = null,
            fakeDeviceTimestampMs = fakeTimestamp
        )

        // When
        val snapshot = testedProducer.capture(fakeContext).doneValue()

        // Then
        assertThat(snapshot).isNull()
        verify(mockTouchPrivacyManager).replaceCurrentTouchOverrideAreas(emptyMap())
    }

    @Test
    fun `M return null W capture { no windows }`(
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
        val snapshot = testedProducer.capture(fakeContext).doneValue()

        // Then
        assertThat(snapshot).isNull()
    }

    @Test
    fun `M stamp the timestamp from device time plus view offset W capture()`(
        @Forgery fakeBounds: GlobalBounds,
        @StringForgery fakeViewId: String,
        @LongForgery(min = 0L, max = 100_000L) fakeOffset: Long,
        @LongForgery(min = 0L, max = Long.MAX_VALUE / 2) fakeTimestamp: Long
    ) {
        // Given
        val testedProducer = producer(
            windows = listOf(mockWindow(fakeBounds)),
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), fakeOffset),
            fakeDeviceTimestampMs = fakeTimestamp
        )

        // When
        val result = testedProducer.capture(fakeContext).doneValue()

        // Then
        val snapshot = checkNotNull(result) { "Expected a captured snapshot with the current RUM scope" }
        assertThat(snapshot.timestamp).isEqualTo(fakeTimestamp + fakeOffset)
        assertThat(snapshot.scope).isEqualTo(RumViewIdentityScope(fakeViewId))
        verify(mockTouchPrivacyManager).replaceCurrentTouchOverrideAreas(emptyMap())
    }

    @Test
    fun `M size the viewport from the first window W capture { multiple windows }`(
        @Forgery fakeFirstBounds: GlobalBounds,
        @Forgery fakeSecondBounds: GlobalBounds,
        @StringForgery fakeViewId: String,
        @LongForgery(min = 0L, max = 10_000L) fakeWidth: Long,
        @LongForgery(min = 0L, max = 10_000L) fakeHeight: Long,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val fakeViewportSize = CapturedViewportSize(fakeWidth, fakeHeight)
        val stubFirstWindow = mockWindow(fakeFirstBounds)
        val testedProducer = producer(
            windows = listOf(stubFirstWindow, mockWindow(fakeSecondBounds)),
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), 0L),
            fakeDeviceTimestampMs = fakeTimestamp,
            resolveViewportSize = { window ->
                if (window === stubFirstWindow) fakeViewportSize else CapturedViewportSize(0L, 0L)
            }
        )

        // When
        val result = testedProducer.capture(fakeContext).doneValue()

        // Then
        val snapshot = checkNotNull(result) { "Expected a captured snapshot with the current RUM scope" }
        assertThat(snapshot.viewportSize).isEqualTo(fakeViewportSize)
    }

    @Test
    fun `M return null W capture { every window is filtered out }`(
        @Forgery fakeBounds: GlobalBounds,
        @Forgery fakeViewId: UUID,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val stubHiddenWindow = mockWindow(fakeBounds)
        whenever(stubHiddenWindow.isShown).thenReturn(false)
        val testedProducer = producer(
            windows = listOf(stubHiddenWindow),
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId.toString()), 0L),
            fakeDeviceTimestampMs = fakeTimestamp
        )

        // When
        val snapshot = testedProducer.capture(fakeContext)

        // Then
        assertThat(snapshot).isNull()
    }

    @Test
    fun `M assemble windows under one synthetic root in order W capture { multiple windows }`(
        @Forgery fakeFirstBounds: GlobalBounds,
        @Forgery fakeSecondBounds: GlobalBounds,
        @StringForgery fakeViewId: String,
        @LongForgery(min = 0L) fakeOffset: Long,
        @LongForgery fakeTimestamp: Long
    ) {
        // Given
        val mockFirstWindow = mockWindow(fakeFirstBounds)
        val mockSecondWindow = mockWindow(fakeSecondBounds)
        val testedProducer = producer(
            windows = listOf(mockFirstWindow, mockSecondWindow),
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), fakeOffset),
            fakeDeviceTimestampMs = fakeTimestamp
        )

        // When
        val snapshot = testedProducer.capture(fakeContext).doneValue()

        // Then
        val capturedSnapshot = checkNotNull(snapshot) { "Expected a snapshot containing both windows" }
        val root = checkNotNull(capturedSnapshot.root) { "Expected a synthetic screen root" }
        assertThat(root.kind).isEqualTo(CapturedLayerKind.SYNTHETIC_SCREEN_ROOT)
        assertThat(root.children).hasSize(2)
        val windowLayerIds = capturedSnapshot.layers
            .filter { it.kind == CapturedLayerKind.WINDOW_ROOT }
            .map { it.identity }
        assertThat(root.children.map { it.identity }).isEqualTo(windowLayerIds)
        assertThat(root.children.map { it.identity.localId }).containsExactly(
            mockViewIdentifierResolver.resolveViewId(mockFirstWindow).toString(),
            mockViewIdentifierResolver.resolveViewId(mockSecondWindow).toString()
        )
    }

    @Test
    fun `M produce a snapshot that passes full validation W capture { mixed tree }`(
        @Forgery fakeWindowBounds: GlobalBounds,
        @Forgery fakeTextBounds: GlobalBounds,
        @StringForgery fakeViewId: String,
        @LongForgery(min = 0L) fakeOffset: Long,
        @LongForgery fakeTimestamp: Long,
        @StringForgery fakeText: String,
        @IntForgery(min = 0, max = 0xFFFFFF) fakeTextColor: Int
    ) {
        // Given
        val mockWindow = mockWindow(fakeWindowBounds)
        val mockTextView: TextView = mock {
            on { compoundDrawables } doReturn arrayOfNulls(4)
            on { isShown } doReturn true
            on { width } doReturn fakeTextBounds.width.toInt()
            on { height } doReturn fakeTextBounds.height.toInt()
            on { getTag(any()) } doReturn null
            on { text } doReturn fakeText
            on { background } doReturn null
            on { currentTextColor } doReturn fakeTextColor
        }
        whenever(mockViewIdentifierResolver.resolveViewId(mockTextView)).thenReturn(nextViewId.getAndIncrement())
        whenever(mockViewBoundsResolver.resolveViewGlobalBounds(mockTextView, fakeDensity)).thenReturn(fakeTextBounds)
        whenever(mockWindow.childCount).thenReturn(1)
        whenever(mockWindow.getChildAt(0)).thenReturn(mockTextView)
        val testedProducer = producer(
            windows = listOf(mockWindow),
            scope = CapturedRumViewScope(RumViewIdentityScope(fakeViewId), fakeOffset),
            fakeDeviceTimestampMs = fakeTimestamp
        )

        // When
        val snapshot = testedProducer.capture(fakeContext).doneValue()

        // Then
        val capturedSnapshot = checkNotNull(snapshot) { "Expected a snapshot containing the mixed tree" }
        val validation = DefaultCapturedTreeValidator().validate(capturedSnapshot)
        assertThat(validation).isEqualTo(CaptureValidationResult.Valid)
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
        val testedProducer = isolatedIdentityProducer(fakeCopiedWindow, fakeScope, fakeTimestamp)

        // When
        val firstResult = testedProducer.capture(fakeContext)
        val secondResult = testedProducer.capture(fakeContext)

        // Then
        val first = checkNotNull(firstResult) as CapturedNativeSnapshot
        val second = checkNotNull(secondResult) as CapturedNativeSnapshot
        val fakeIdentities = argumentCaptor<CapturedIdentity>()
        val fakeFactories = argumentCaptor<CapturedIdentityFactory>()
        verify(mockIdentityTraversal, times(2)).traverseWindow(
            eq(mockIdentityRoot),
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
        val testedProducer = isolatedIdentityProducer(fakeCopiedWindow, fakeFirstScope, fakeTimestamp)

        // When
        val firstResult = testedProducer.capture(fakeContext)
        whenever(mockIdentityScopeProvider.currentScope()).thenReturn(fakeSecondScope)
        val secondResult = testedProducer.capture(fakeContext)

        // Then
        val first = checkNotNull(firstResult) as CapturedNativeSnapshot
        val second = checkNotNull(secondResult) as CapturedNativeSnapshot
        val fakeIdentities = argumentCaptor<CapturedIdentity>()
        val fakeFactories = argumentCaptor<CapturedIdentityFactory>()
        verify(mockIdentityTraversal, times(2)).traverseWindow(
            eq(mockIdentityRoot),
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

    private fun isolatedIdentityProducer(
        fakeCopiedWindow: CapturedNativeWindow,
        fakeScope: CapturedRumViewScope,
        fakeTimestamp: Long
    ): AndroidCapturedSnapshotProducer {
        val fakeWindows = ActiveWindowSource.Snapshot(listOf(mockIdentityRoot), 0L, 0L, 0L)
        whenever(mockIdentityWindowSource.snapshot()).thenReturn(fakeWindows)
        whenever(mockIdentityWindowSource.isCurrent(fakeWindows)).thenReturn(true)
        whenever(mockIdentityScopeProvider.currentScope()).thenReturn(fakeScope)
        whenever(mockIdentityTimeProvider.getDeviceTimestampMillis()).thenReturn(fakeTimestamp)
        whenever(mockViewIdentifierResolver.resolveViewId(mockIdentityRoot)).thenReturn(nextViewId.getAndIncrement())
        whenever(mockIdentityTraversal.traverseWindow(eq(mockIdentityRoot), any(), any(), eq(fakeContext)))
            .thenAnswer { invocation ->
                val fakeRoot = fakeCopiedWindow.views.first().copy(
                    identity = invocation.getArgument<CapturedIdentity>(1),
                    parentIndex = -1
                )
                WindowCopyResult.Present(fakeCopiedWindow.copy(views = listOf(fakeRoot)), emptyMap())
            }
        return AndroidCapturedSnapshotProducer(
            windowSource = mockIdentityWindowSource,
            scopeProvider = mockIdentityScopeProvider,
            timeProvider = mockIdentityTimeProvider,
            traversal = mockIdentityTraversal,
            touchPrivacyManager = mockTouchPrivacyManager,
            viewIdentifierResolver = mockViewIdentifierResolver,
            isMainThreadWindow = { true },
            resolveViewportSize = { CapturedViewportSize(0L, 0L) }
        )
    }
}
