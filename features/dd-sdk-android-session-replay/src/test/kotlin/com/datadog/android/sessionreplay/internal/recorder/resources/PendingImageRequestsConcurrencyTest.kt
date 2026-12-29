/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.recorder.resources.PendingImageRequests.Companion.MAX_PENDING_BYTES
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class PendingImageRequestsConcurrencyTest {

    @Mock
    lateinit var mockBuildSdkVersionProvider: BuildSdkVersionProvider

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @StringForgery
    lateinit var fakeKey: String

    @StringForgery
    lateinit var fakeOtherKey: String

    @StringForgery
    lateinit var fakeResourceId: String

    @LongForgery(min = 0, max = MAX_PENDING_BYTES)
    var fakeByteCount: Long = 0L

    private lateinit var fakeExecutor: ExecutorService

    @BeforeEach
    fun `set up`() {
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        fakeExecutor = Executors.newFixedThreadPool(CONCURRENT_CAPTURES)
    }

    @AfterEach
    fun `tear down`() {
        fakeExecutor.shutdownNow()
        assertThat(fakeExecutor.awaitTermination(AWAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue()
    }

    @Test
    fun `M start one request and complete both captures W start() + onSuccess() { same key, two threads }`() {
        repeat(RACE_ROUNDS) {
            // Given
            val testedRequests = newRequests()
            val fakeCallbacks = List(CONCURRENT_CAPTURES) { RecordingCallback() }

            // When
            val requests = startConcurrently(
                testedRequests,
                fakeCallbacks.map { callback -> Capture(CaptureKey.OfBitmap(fakeKey), fakeByteCount, callback) }
            )
            requests.filterNotNull().forEach { request -> request.onSuccess(fakeResourceId) }

            // Then
            assertThat(requests.filterNotNull()).hasSize(1)
            fakeCallbacks.forEach { callback ->
                assertThat(callback.resourceIds).containsExactly(fakeResourceId)
                assertThat(callback.failureCount.get()).isZero()
            }
        }
    }

    @Test
    fun `M admit one capture and fail the other W start() { each of two threads fills the budget }`() {
        repeat(RACE_ROUNDS) {
            // Given
            val testedRequests = newRequests()
            val fakeCallbacks = List(CONCURRENT_CAPTURES) { RecordingCallback() }
            val fakeCaptures = listOf(
                Capture(CaptureKey.OfBitmap(fakeKey), MAX_PENDING_BYTES, fakeCallbacks[0]),
                Capture(CaptureKey.OfBitmap("$fakeKey-$fakeOtherKey"), MAX_PENDING_BYTES, fakeCallbacks[1])
            )

            // When
            val requests = startConcurrently(testedRequests, fakeCaptures)
            requests.filterNotNull().forEach { request -> request.onSuccess(fakeResourceId) }
            val laterRequest = testedRequests.start(
                CaptureKey.OfBitmap("$fakeKey-later"),
                MAX_PENDING_BYTES,
                emptySet(),
                RecordingCallback(),
                findPublishedResource = { null }
            )

            // Then
            assertThat(requests.filterNotNull()).hasSize(1)
            assertThat(fakeCallbacks.flatMap { callback -> callback.resourceIds }).containsExactly(fakeResourceId)
            assertThat(fakeCallbacks.sumOf { callback -> callback.failureCount.get() }).isEqualTo(1)
            assertThat(laterRequest).isNotNull
        }
    }

    private fun newRequests(): PendingImageRequests =
        PendingImageRequests(mockInternalLogger, mockBuildSdkVersionProvider, maxHeapBytes = Long.MAX_VALUE)

    private fun startConcurrently(
        testedRequests: PendingImageRequests,
        captures: List<Capture>
    ): List<PendingImageRequests.Request?> {
        val barrier = CyclicBarrier(captures.size)
        val futures = captures.map { capture ->
            fakeExecutor.submit<PendingImageRequests.Request?> {
                barrier.await(AWAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                testedRequests.start(capture.key, capture.byteCount, emptySet(), capture.callback) { null }
            }
        }
        return futures.map { future -> future.get(AWAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
    }

    private class Capture(
        val key: CaptureKey,
        val byteCount: Long,
        val callback: RecordingCallback
    )

    private class RecordingCallback : ResourceResolverCallback {
        val resourceIds = CopyOnWriteArrayList<String>()
        val failureCount = AtomicInteger()

        override fun onSuccess(resourceId: String) {
            resourceIds.add(resourceId)
        }

        override fun onFailure() {
            failureCount.incrementAndGet()
        }
    }

    private companion object {
        const val CONCURRENT_CAPTURES = 2
        const val RACE_ROUNDS = 1_000
        const val AWAIT_TIMEOUT_SECONDS = 10L
    }
}
