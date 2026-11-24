/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Extensions(
    ExtendWith(ForgeExtension::class)
)
@ForgeConfiguration(ForgeConfigurator::class)
internal class PixelRasterBudgetTest {

    @Test
    fun `M return the raster W reserveAndRasterize() { exactly the budget }`(
        @LongForgery(min = 1, max = 1_000_000) fakeBytes: Long
    ) {
        // Given
        val testedBudget = PixelRasterBudget(limitBytes = fakeBytes)
        val fakeRaster = Any()

        // When
        val result = testedBudget.reserveAndRasterize(fakeBytes) { fakeRaster }

        // Then
        assertThat(result).isSameAs(fakeRaster)
    }

    @Test
    fun `M not rasterize W reserveAndRasterize() { over the budget }`(
        @LongForgery(min = 1, max = 1_000_000) fakeBytes: Long
    ) {
        // Given
        val testedBudget = PixelRasterBudget(limitBytes = fakeBytes)
        var isRasterized = false

        // When
        val result = testedBudget.reserveAndRasterize(fakeBytes + 1) {
            isRasterized = true
            Any()
        }

        // Then
        assertThat(result).isNull()
        assertThat(isRasterized).isFalse()
    }

    @Test
    fun `M refuse what no longer fits W reserveAndRasterize() { earlier rasters kept }`(
        @LongForgery(min = 1, max = 1_000_000) fakeBytes: Long
    ) {
        // Given
        val testedBudget = PixelRasterBudget(limitBytes = fakeBytes * 2)

        // When
        val first = testedBudget.reserveAndRasterize(fakeBytes) { Any() }
        val second = testedBudget.reserveAndRasterize(fakeBytes) { Any() }
        val third = testedBudget.reserveAndRasterize(1) { Any() }

        // Then
        assertThat(first).isNotNull()
        assertThat(second).isNotNull()
        assertThat(third).isNull()
    }

    @Test
    fun `M give the bytes back W reserveAndRasterize() { nothing rasterized }`(
        @LongForgery(min = 1, max = 1_000_000) fakeBytes: Long
    ) {
        // Given
        val testedBudget = PixelRasterBudget(limitBytes = fakeBytes)

        // When
        val failed = testedBudget.reserveAndRasterize<Any>(fakeBytes) { null }
        val retried = testedBudget.reserveAndRasterize(fakeBytes) { Any() }

        // Then
        assertThat(failed).isNull()
        assertThat(retried).isNotNull()
    }

    @Test
    fun `M never grant more than the budget W reserveAndRasterize() { concurrent callers }`() {
        // Given
        val fakeLimit = 50L
        val fakeCallers = 8
        val fakeAttemptsPerCaller = 100
        val testedBudget = PixelRasterBudget(limitBytes = fakeLimit)
        val granted = AtomicInteger()
        val ready = CountDownLatch(1)
        val done = CountDownLatch(fakeCallers)
        val executor = Executors.newFixedThreadPool(fakeCallers)

        // When
        repeat(fakeCallers) {
            executor.execute {
                ready.await()
                repeat(fakeAttemptsPerCaller) {
                    if (testedBudget.reserveAndRasterize(1) { Any() } != null) granted.incrementAndGet()
                }
                done.countDown()
            }
        }
        ready.countDown()
        val isCompleted = done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        executor.shutdownNow()

        // Then
        assertThat(isCompleted).isTrue()
        assertThat(granted.get()).isEqualTo(fakeLimit.toInt())
    }

    private companion object {
        const val TIMEOUT_SECONDS = 30L
    }
}
