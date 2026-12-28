/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.integration

import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageWorkExecutor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import java.util.concurrent.ExecutorService

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class ResourceBacklogTest {
    @Mock lateinit var mockLogger: InternalLogger

    @Mock lateinit var mockImageExecutor: ExecutorService

    @AfterEach
    fun tearDown() { Mockito.framework().clearInlineMocks() }

    @Test
    fun `M persist every accepted custom resource W registerCustomBatch { quiet screen and context delayed }`() {
        // Given
        val loop = ReplayTestScheduler()
        val fixture = ResourceWriteFixture(
            loop,
            mockLogger,
            ImageWorkExecutor(mockImageExecutor),
            contextDelayNs = 250_000_000L
        ) { _, _ -> }

        // When
        fixture.registerCustomBatch(65)
        loop.drain()

        // Then
        fixture.assertCustomPersisted(65)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M persist beyond event expiry W registerCustomBatch { job cap and quiet screen }`(embedded: Boolean) {
        // Given
        val loop = ReplayTestScheduler()
        val fixture = ResourceWriteFixture(
            loop,
            mockLogger,
            ImageWorkExecutor(mockImageExecutor),
            contextDelayNs = 2_000_000_000L,
            withoutView = embedded
        ) { _, _ -> }

        // When
        repeat(3) {
            fixture.registerCustomBatch(1025, embedded)
            loop.drain()
        }

        // Then
        fixture.assertCustomPersisted(1025)
    }

    @Test
    fun `M reject unadmitted payloads and recover W registerCustomBatch { byte cap and delayed persistence }`() {
        // Given
        val loop = ReplayTestScheduler()
        val fixture = ResourceWriteFixture(
            loop,
            mockLogger,
            ImageWorkExecutor(mockImageExecutor, maxEncodedBytes = 256 * 1024),
            persistenceDelayNs = 2_000_000_000L
        ) { _, _ -> }

        // When
        fixture.registerCustomBatch(65, payloadBytes = 128 * 1024)
        loop.drain()

        // Then
        fixture.assertCustomPersisted(2, maxPending = 2)
        assertThat(fixture.isCurrent("custom-64")).isFalse()
        fixture.registerCustomBatch(65)
        loop.drain()
        fixture.assertCustomPersisted(65)
    }
}
