/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.timber

import com.datadog.android.log.LogLevel
import com.datadog.android.log.Logger
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.verify
import org.mockito.quality.Strictness
import timber.log.Timber

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class DatadogTreeTest {

    lateinit var testedTree: Timber.Tree

    @Mock
    lateinit var mockLogger: Logger

    @StringForgery
    lateinit var fakeMessage: String

    @BeforeEach
    fun `set up`() {
        testedTree = DatadogTree(mockLogger)
        Timber.plant(testedTree)
    }

    @AfterEach
    fun `tear down`() {
        Timber.uprootAll()
    }

    @Test
    fun `tree logs message with verbose level`() {
        Timber.v(fakeMessage)

        verify(mockLogger)
            .log(LogLevel.TRACE, fakeMessage, null, emptyMap())
    }

    @Test
    fun `tree logs message with debug level`() {
        Timber.d(fakeMessage)

        verify(mockLogger)
            .log(LogLevel.DEBUG, fakeMessage, null, emptyMap())
    }

    @Test
    fun `tree logs message with info level`() {
        Timber.i(fakeMessage)

        verify(mockLogger)
            .log(LogLevel.INFO, fakeMessage, null, emptyMap())
    }

    @Test
    fun `tree logs message with warning level`() {
        Timber.w(fakeMessage)

        verify(mockLogger)
            .log(LogLevel.WARN, fakeMessage, null, emptyMap())
    }

    @Test
    fun `tree logs message with error level`() {
        Timber.e(fakeMessage)

        verify(mockLogger)
            .log(LogLevel.ERROR, fakeMessage, null, emptyMap())
    }

    @Test
    fun `tree logs message with assert level`() {
        Timber.wtf(fakeMessage)

        verify(mockLogger)
            .log(LogLevel.CRITICAL, fakeMessage, null, emptyMap())
    }

    @Test
    fun `tree logs message with tag`(
        @StringForgery fakeTag: String
    ) {
        // When
        Timber.tag(fakeTag)
        Timber.d(fakeMessage)

        // Then
        verify(mockLogger)
            .log(LogLevel.DEBUG, fakeMessage, null, mapOf("timber.tag" to fakeTag))
    }
}
