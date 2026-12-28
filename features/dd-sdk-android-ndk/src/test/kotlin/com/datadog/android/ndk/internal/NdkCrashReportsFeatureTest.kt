/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.ndk.internal

import android.content.Context
import com.datadog.android.api.InternalLogger
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.File

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class NdkCrashReportsFeatureTest {

    private lateinit var testedFeature: NdkCrashReportsFeature

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockContext: Context

    @TempDir
    lateinit var fakeTempDir: File

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        testedFeature = NdkCrashReportsFeature(mockSdkCore)
    }

    @Test
    fun `M resolve to PENDING int state W consentToInt() { PENDING }`() {
        // When / Then
        assertThat(testedFeature.consentToInt(TrackingConsent.PENDING)).isEqualTo(
            NdkCrashReportsFeature.TRACKING_CONSENT_PENDING
        )
    }

    @Test
    fun `M resolve to GRANTED int state W consentToInt() { GRANTED }`() {
        // When / Then
        assertThat(testedFeature.consentToInt(TrackingConsent.GRANTED)).isEqualTo(
            NdkCrashReportsFeature.TRACKING_CONSENT_GRANTED
        )
    }

    @Test
    fun `M resolve to NOT_GRANTED int state W consentToInt() { NOT_GRANTED }`() {
        // When / Then
        assertThat(testedFeature.consentToInt(TrackingConsent.NOT_GRANTED)).isEqualTo(
            NdkCrashReportsFeature.TRACKING_CONSENT_NOT_GRANTED
        )
    }

    @Test
    fun `M create directory and log error W onInitialize() { registerSignalHandler throws UnsatisfiedLinkError }`(
        @Forgery fakeTrackingConsent: TrackingConsent
    ) {
        // Given
        whenever(mockSdkCore.rootStorageDir) doReturn fakeTempDir
        whenever(mockSdkCore.trackingConsent) doReturn fakeTrackingConsent
        testedFeature.nativeLibraryLoaded = true

        // When
        assertDoesNotThrow { testedFeature.onInitialize(mockContext) }

        // Then
        val ndkCrashDirectory = File(fakeTempDir, NdkCrashReportsFeature.NDK_CRASH_REPORTS_FOLDER)
        assertThat(ndkCrashDirectory.exists()).isTrue()
        assertThat(testedFeature.signalHandlerRegistered).isFalse()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            NdkCrashReportsFeature.ERROR_REGISTERING_SIGNAL_HANDLER_MESSAGE,
            UnsatisfiedLinkError::class.java
        )
    }

    @Test
    fun `M do nothing and log error W onInitialize() { nativeLibrary not loaded }`(
        @Forgery fakeTrackingConsent: TrackingConsent
    ) {
        // Given
        whenever(mockSdkCore.rootStorageDir) doReturn fakeTempDir
        whenever(mockSdkCore.trackingConsent) doReturn fakeTrackingConsent

        // When
        assertDoesNotThrow { testedFeature.onInitialize(mockContext) }

        // Then
        val ndkCrashDirectory = File(fakeTempDir, NdkCrashReportsFeature.NDK_CRASH_REPORTS_FOLDER)
        assertThat(ndkCrashDirectory.exists()).isFalse()
        assertThat(testedFeature.nativeLibraryLoaded).isFalse()
        assertThat(testedFeature.signalHandlerRegistered).isFalse()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            NdkCrashReportsFeature.ERROR_LOADING_NATIVE_MESSAGE,
            UnsatisfiedLinkError::class.java
        )
    }

    @Test
    fun `M do nothing and log warning W onInitialize() { no root storage dir }`(
        @Forgery fakeTrackingConsent: TrackingConsent
    ) {
        // Given
        whenever(mockSdkCore.rootStorageDir) doReturn null
        whenever(mockSdkCore.trackingConsent) doReturn fakeTrackingConsent
        testedFeature.nativeLibraryLoaded = true

        // When
        assertDoesNotThrow { testedFeature.onInitialize(mockContext) }

        // Then
        val ndkCrashDirectory = File(fakeTempDir, NdkCrashReportsFeature.NDK_CRASH_REPORTS_FOLDER)
        assertThat(ndkCrashDirectory.exists()).isFalse()
        assertThat(testedFeature.signalHandlerRegistered).isFalse()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            NdkCrashReportsFeature.NO_SDK_ROOT_DIR_MESSAGE
        )
    }

    @Test
    fun `M skip subsequent JNI calls W onInitialize() + onConsentUpdated() + onStop() { register failed }`(
        @Forgery fakeInitialConsent: TrackingConsent,
        @Forgery fakeNewConsent: TrackingConsent
    ) {
        // Given
        whenever(mockSdkCore.rootStorageDir) doReturn fakeTempDir
        whenever(mockSdkCore.trackingConsent) doReturn fakeInitialConsent
        testedFeature.nativeLibraryLoaded = true

        // When
        assertDoesNotThrow {
            testedFeature.onInitialize(mockContext)
            testedFeature.onConsentUpdated(fakeInitialConsent, fakeNewConsent)
            testedFeature.onStop()
        }

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            NdkCrashReportsFeature.ERROR_REGISTERING_SIGNAL_HANDLER_MESSAGE,
            UnsatisfiedLinkError::class.java
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @Test
    fun `M do nothing W onStop() { signal handler not registered }`() {
        // Given
        testedFeature.nativeLibraryLoaded = true
        testedFeature.signalHandlerRegistered = false

        // When
        assertDoesNotThrow { testedFeature.onStop() }

        // Then
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M catch UnsatisfiedLinkError and log error W onStop() { signal handler registered }`() {
        // Given
        testedFeature.nativeLibraryLoaded = true
        testedFeature.signalHandlerRegistered = true

        // When
        assertDoesNotThrow { testedFeature.onStop() }

        // Then
        assertThat(testedFeature.signalHandlerRegistered).isFalse()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            NdkCrashReportsFeature.ERROR_UNREGISTERING_SIGNAL_HANDLER_MESSAGE,
            UnsatisfiedLinkError::class.java
        )
    }

    @Test
    fun `M do nothing W onConsentUpdated() { signal handler not registered }`(
        @Forgery fakePreviousConsent: TrackingConsent,
        @Forgery fakeNewConsent: TrackingConsent
    ) {
        // Given
        testedFeature.nativeLibraryLoaded = true
        testedFeature.signalHandlerRegistered = false

        // When
        assertDoesNotThrow { testedFeature.onConsentUpdated(fakePreviousConsent, fakeNewConsent) }

        // Then
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M catch UnsatisfiedLinkError and log error W onConsentUpdated() { signal handler registered }`(
        @Forgery fakePreviousConsent: TrackingConsent,
        @Forgery fakeNewConsent: TrackingConsent
    ) {
        // Given
        testedFeature.nativeLibraryLoaded = true
        testedFeature.signalHandlerRegistered = true

        // When
        assertDoesNotThrow { testedFeature.onConsentUpdated(fakePreviousConsent, fakeNewConsent) }

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            NdkCrashReportsFeature.ERROR_UPDATING_TRACKING_CONSENT_MESSAGE,
            UnsatisfiedLinkError::class.java,
            onlyOnce = true
        )
    }
}
