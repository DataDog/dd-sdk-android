/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.repository

import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
internal class MaxStaleAgeTest {

    @LongForgery(min = 1_000L, max = 86_400_000L)
    var fakeLimitMs: Long = 0L

    @LongForgery(min = 0L, max = 1_000_000_000L)
    var fakeElapsedMs: Long = 0L

    private lateinit var testedMaxStaleAge: MaxStaleAge

    @BeforeEach
    fun `set up`() {
        testedMaxStaleAge = MaxStaleAge(fakeLimitMs) { fakeElapsedMs }
    }

    @Test
    fun `M not be past W isPast() {age below the limit}`() {
        // Given
        val receivedElapsedMs = testedMaxStaleAge.receivedNow()
        fakeElapsedMs += fakeLimitMs - 1

        // When / Then
        assertThat(testedMaxStaleAge.isPast(receivedElapsedMs)).isFalse()
    }

    @Test
    fun `M be past W isPast() {age at the limit}`() {
        // Given
        val receivedElapsedMs = testedMaxStaleAge.receivedNow()
        fakeElapsedMs += fakeLimitMs

        // When / Then
        assertThat(testedMaxStaleAge.isPast(receivedElapsedMs)).isTrue()
    }

    @Test
    fun `M return the rest of the limit W remainingMs()`(
        @LongForgery(min = 0L, max = 1_000L) fakeAgeMs: Long
    ) {
        // Given
        val receivedElapsedMs = testedMaxStaleAge.receivedNow()
        fakeElapsedMs += fakeAgeMs

        // When / Then
        assertThat(testedMaxStaleAge.remainingMs(receivedElapsedMs)).isEqualTo(fakeLimitMs - fakeAgeMs)
    }

    @Test
    fun `M return 0 W remainingMs() {age past the limit}`(
        @LongForgery(min = 0L, max = 1_000L) fakeExtraMs: Long
    ) {
        // Given
        val receivedElapsedMs = testedMaxStaleAge.receivedNow()
        fakeElapsedMs += fakeLimitMs + fakeExtraMs

        // When / Then
        assertThat(testedMaxStaleAge.remainingMs(receivedElapsedMs)).isZero()
    }

    @Test
    fun `M count the age from storage W receivedAt()`(
        @LongForgery(min = 1_000_000L, max = 2_000_000_000_000L) fakeNowMs: Long,
        @LongForgery(min = 0L, max = 1_000L) fakeStoredAgeMs: Long
    ) {
        // When
        val receivedElapsedMs = testedMaxStaleAge.receivedAt(fakeNowMs - fakeStoredAgeMs, fakeNowMs)

        // Then
        assertThat(testedMaxStaleAge.remainingMs(receivedElapsedMs)).isEqualTo(fakeLimitMs - fakeStoredAgeMs)
    }

    @Test
    fun `M count no negative age W receivedAt() {storage time in the future}`(
        @LongForgery(min = 1_000_000L, max = 2_000_000_000_000L) fakeNowMs: Long,
        @LongForgery(min = 1L, max = 1_000L) fakeAheadMs: Long
    ) {
        // When
        val receivedElapsedMs = testedMaxStaleAge.receivedAt(fakeNowMs + fakeAheadMs, fakeNowMs)

        // Then
        assertThat(receivedElapsedMs).isEqualTo(fakeElapsedMs)
    }

    @Test
    fun `M be past the limit W receivedAt() {stored time not valid}`(
        @LongForgery(min = 1_000_000L, max = 2_000_000_000_000L) fakeNowMs: Long,
        @LongForgery(max = 1L) fakeStoredAtMs: Long
    ) {
        // When
        val receivedElapsedMs = testedMaxStaleAge.receivedAt(fakeStoredAtMs, fakeNowMs)

        // Then
        assertThat(testedMaxStaleAge.isPast(receivedElapsedMs)).isTrue()
    }

    @Test
    fun `M return the limit W remainingMs() {limit near Long MAX_VALUE}`(
        @LongForgery(min = 0L, max = 1_000L) fakeOffsetMs: Long
    ) {
        // Given
        val fakeLimitMs = Long.MAX_VALUE - fakeOffsetMs
        val maxStaleAge = MaxStaleAge(fakeLimitMs) { fakeElapsedMs }

        // When / Then
        assertThat(maxStaleAge.remainingMs(maxStaleAge.receivedNow())).isEqualTo(fakeLimitMs)
    }

    @Test
    fun `M never be past W isPast() {no limit}`(
        @LongForgery(min = 0L) fakeReceivedElapsedMs: Long
    ) {
        // When / Then
        assertThat(MaxStaleAge.NONE.isPast(fakeReceivedElapsedMs)).isFalse()
        assertThat(MaxStaleAge.NONE.remainingMs(fakeReceivedElapsedMs)).isNull()
    }
}
