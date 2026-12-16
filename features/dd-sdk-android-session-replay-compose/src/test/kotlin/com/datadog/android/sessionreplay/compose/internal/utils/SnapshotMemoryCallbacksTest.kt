/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.content.ComponentCallbacks2
import android.content.Context
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.compose.test.awaitCollection
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.IntForgery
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
import org.mockito.kotlin.doThrow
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
internal class SnapshotMemoryCallbacksTest {

    @Mock
    private lateinit var mockApplicationContext: Context

    @Mock
    private lateinit var mockSnapshotter: PainterBitmapSnapshotter

    @Mock
    private lateinit var mockInternalLogger: InternalLogger

    private lateinit var testedCallbacks: SnapshotMemoryCallbacks

    @BeforeEach
    fun `set up`() {
        testedCallbacks = SnapshotMemoryCallbacks(
            mockApplicationContext,
            WeakReference(mockSnapshotter),
            mockInternalLogger
        )
    }

    @Test
    fun `M trim the snapshotter W onTrimMemory()`(@IntForgery fakeLevel: Int) {
        // When
        testedCallbacks.onTrimMemory(fakeLevel)

        // Then
        verify(mockSnapshotter).trimMemory(fakeLevel)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `M trim the snapshotter completely W onLowMemory()`() {
        // When
        testedCallbacks.onLowMemory()

        // Then
        verify(mockSnapshotter).trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    @Test
    fun `M unregister itself W onTrimMemory() { snapshotter was collected }`(@IntForgery fakeLevel: Int) {
        // Given
        val collectedCallbacks = SnapshotMemoryCallbacks(
            mockApplicationContext,
            WeakReference<PainterBitmapSnapshotter>(null),
            mockInternalLogger
        )

        // When
        collectedCallbacks.onTrimMemory(fakeLevel)

        // Then
        verify(mockApplicationContext).unregisterComponentCallbacks(collectedCallbacks)
        verifyNoInteractions(mockSnapshotter, mockInternalLogger)
    }

    @Test
    fun `M log and not throw W onTrimMemory() { trimming fails }`(
        @IntForgery fakeLevel: Int,
        @StringForgery fakeMessage: String
    ) {
        // Given
        val fakeException = IllegalStateException(fakeMessage)
        doThrow(fakeException).whenever(mockSnapshotter).trimMemory(fakeLevel)

        // When
        testedCallbacks.onTrimMemory(fakeLevel)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            "Failed to trim the Compose painter snapshots",
            throwable = fakeException,
            onlyOnce = true
        )
    }

    @Test
    fun `M not keep the logger alive W constructor { logger is not referenced elsewhere }`() {
        // Given
        val (fakeCallbacks, fakeLoggerRef) = callbacksOfUnreferencedLogger()

        // When
        fakeLoggerRef.awaitCollection()

        // Then
        assertThat(fakeLoggerRef.get()).isNull()
        Reference.reachabilityFence(fakeCallbacks)
    }

    private fun callbacksOfUnreferencedLogger(): Pair<SnapshotMemoryCallbacks, WeakReference<InternalLogger>> {
        val fakeLogger = object : InternalLogger by mockInternalLogger {}
        val fakeCallbacks = SnapshotMemoryCallbacks(
            mockApplicationContext,
            WeakReference(mockSnapshotter),
            fakeLogger
        )
        return fakeCallbacks to WeakReference(fakeLogger)
    }
}
