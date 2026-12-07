/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.recorder.resources.PendingImageRequests.Companion.MAX_PENDING_BYTES
import com.datadog.android.sessionreplay.recorder.resources.DrawableCopier
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.lang.ref.WeakReference

// This class has no MockitoExtension, whose session holds every mock created on the test thread, so that the
// bitmaps reserved here are mocks that nothing in the test holds.
@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class PendingImageRequestsGarbageCollectionTest {

    private lateinit var testedRequests: PendingImageRequests

    private val mockCallback: ResourceResolverCallback = mock()
    private val mockOtherCallback: ResourceResolverCallback = mock()
    private val mockOtherBitmap: Bitmap = mock()
    private val stubBuildSdkVersionProvider: BuildSdkVersionProvider = mock()

    @BeforeEach
    fun `set up`() {
        whenever(stubBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        testedRequests = PendingImageRequests(
            mock<InternalLogger>(),
            stubBuildSdkVersionProvider,
            maxHeapBytes = Long.MAX_VALUE
        )
    }

    @Test
    fun `M not keep the bitmap alive and release its pixels W onSuccess() or onFailure() + start() { bitmap freed }`(
        @BoolForgery fakeSucceeded: Boolean,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val (request, bitmapReference) = startRequestHoldingUnreferencedBitmap()
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())

        // When
        repeat(GC_ATTEMPTS) { if (bitmapReference.get() != null) System.gc() }
        if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure()
        val otherRequest = testedRequests.start(
            drawableKey(),
            0L,
            setOf(mockOtherBitmap),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(bitmapReference.get()).isNull()
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M refuse and fail the capture W start() { held bitmap freed, another bitmap with the same identity hash }`(
        @IntForgery fakeIdentityHash: Int
    ) {
        // Given
        testedRequests = PendingImageRequests(
            mock<InternalLogger>(),
            stubBuildSdkVersionProvider,
            maxHeapBytes = Long.MAX_VALUE,
            identityHashOf = { fakeIdentityHash }
        )
        val (_, bitmapReference) = startRequestHoldingUnreferencedBitmap()
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(1)

        // When
        repeat(GC_ATTEMPTS) { if (bitmapReference.get() != null) System.gc() }
        val otherRequest = testedRequests.start(
            drawableKey(),
            0L,
            setOf(mockOtherBitmap),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(bitmapReference.get()).isNull()
        assertThat(otherRequest).isNull()
        verify(mockOtherCallback).onFailure()
    }

    // The bitmap is created here so that nothing in the test holds it once this returns.
    private fun startRequestHoldingUnreferencedBitmap(): Pair<PendingImageRequests.Request, WeakReference<Bitmap>> {
        val bitmap = mock<Bitmap>()
        whenever(bitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        val request = checkNotNull(
            testedRequests.start(drawableKey(), 0L, setOf(bitmap), mockCallback) { null }
        ) { "Expected the capture to start work" }
        return request to WeakReference(bitmap)
    }

    private fun drawableKey(): CaptureKey = CaptureKey.OfDrawable(
        drawable = mock<Drawable>(),
        copier = mock<DrawableCopier>(),
        resources = mock<Resources>(),
        displayMetrics = mock<DisplayMetrics>(),
        width = 0,
        height = 0,
        customResourceIdCacheKey = null,
        holdsDrawableStrongly = true
    )

    private companion object {
        const val GC_ATTEMPTS = 16
    }
}
