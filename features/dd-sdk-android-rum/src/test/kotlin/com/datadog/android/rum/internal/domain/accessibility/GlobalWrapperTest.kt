/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.domain.accessibility

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import com.datadog.android.api.InternalLogger
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.Mockito.mockStatic
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class GlobalWrapperTest {

    private lateinit var testedWrapper: GlobalWrapper

    @Mock
    lateinit var mockApplicationContext: Context

    @Mock
    lateinit var mockContentResolver: ContentResolver

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @BeforeEach
    fun `set up`() {
        whenever(mockApplicationContext.contentResolver) doReturn mockContentResolver

        testedWrapper = GlobalWrapper()
    }

    @Test
    fun `M return setting value and not log W getFloat() { setting present }`(
        @StringForgery fakeKey: String,
        @FloatForgery fakeValue: Float
    ) {
        // Given
        mockStatic(Settings.Global::class.java).use { mockedSettings ->
            mockedSettings.`when`<Float> {
                Settings.Global.getFloat(mockContentResolver, fakeKey, Float.NaN)
            }.thenReturn(fakeValue)

            // When
            val result = testedWrapper.getFloat(
                internalLogger = mockInternalLogger,
                applicationContext = mockApplicationContext,
                key = fakeKey
            )

            // Then
            assertThat(result).isEqualTo(fakeValue)
            verifyNoInteractions(mockInternalLogger)
        }
    }

    @Test
    fun `M return null and not log W getFloat() { setting absent }`(
        @StringForgery fakeKey: String
    ) {
        // Given
        mockStatic(Settings.Global::class.java).use { mockedSettings ->
            mockedSettings.`when`<Float> {
                Settings.Global.getFloat(mockContentResolver, fakeKey, Float.NaN)
            }.thenReturn(Float.NaN)

            // When
            val result = testedWrapper.getFloat(
                internalLogger = mockInternalLogger,
                applicationContext = mockApplicationContext,
                key = fakeKey
            )

            // Then
            assertThat(result).isNull()
            verifyNoInteractions(mockInternalLogger)
        }
    }

    @Test
    fun `M return null and log error W getFloat() { SecurityException }`(
        @StringForgery fakeKey: String,
        @StringForgery fakeMessage: String
    ) {
        // Given
        val fakeException = SecurityException(fakeMessage)
        mockStatic(Settings.Global::class.java).use { mockedSettings ->
            mockedSettings.`when`<Float> {
                Settings.Global.getFloat(mockContentResolver, fakeKey, Float.NaN)
            }.thenThrow(fakeException)

            // When
            val result = testedWrapper.getFloat(
                internalLogger = mockInternalLogger,
                applicationContext = mockApplicationContext,
                key = fakeKey
            )

            // Then
            assertThat(result).isNull()
            mockInternalLogger.verifyLog(
                level = InternalLogger.Level.ERROR,
                target = InternalLogger.Target.MAINTAINER,
                message = "Security exception accessing $fakeKey",
                throwable = fakeException
            )
        }
    }
}
