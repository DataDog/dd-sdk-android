/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class InFlightDetectionsTest {

    @Mock
    lateinit var mockLeader: InFlightDetections.Follower

    @Mock
    lateinit var mockFollower: InFlightDetections.Follower

    @Mock
    lateinit var mockOtherFollower: InFlightDetections.Follower

    private var fakeNowNs = 0L

    private lateinit var testedDetections: InFlightDetections

    @BeforeEach
    fun `set up`() {
        testedDetections = InFlightDetections(CaptureTimeProvider { fakeNowNs }, FAKE_MAX_AGE_NS)
    }

    @Test
    fun `M lead W join() { nothing runs }`(@LongForgery fakeSignature: Long) {
        // When
        val joined = testedDetections.join(fakeSignature, mockLeader)

        // Then
        assertThat(joined).isInstanceOf(InFlightDetections.Joined.Leads::class.java)
    }

    @Test
    fun `M follow the running detection W join() { same signature }`(@LongForgery fakeSignature: Long) {
        // Given
        val leading = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads

        // When
        val joined = testedDetections.join(fakeSignature, mockFollower)

        // Then
        val following = joined as InFlightDetections.Joined.Follows
        assertThat(following.detection).isSameAs(leading.detection)
    }

    @Test
    fun `M lead W join() { another signature runs }`(@LongForgery fakeSignature: Long) {
        // Given
        testedDetections.join(fakeSignature, mockLeader)

        // When
        val joined = testedDetections.join(fakeSignature + 1, mockFollower)

        // Then
        assertThat(joined).isInstanceOf(InFlightDetections.Joined.Leads::class.java)
    }

    @Test
    fun `M tell the followers the resource and not the leader W end(resourceId)`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val leading = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        testedDetections.join(fakeSignature, mockFollower)
        testedDetections.join(fakeSignature, mockOtherFollower)

        // When
        leading.detection.end(fakeResourceId)

        // Then
        verify(mockFollower).onEnded(fakeResourceId)
        verify(mockOtherFollower).onEnded(fakeResourceId)
        verifyNoInteractions(mockLeader)
    }

    @Test
    fun `M tell the followers there is no resource W end(null)`(@LongForgery fakeSignature: Long) {
        // Given
        val leading = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        testedDetections.join(fakeSignature, mockFollower)

        // When
        leading.detection.end(resourceId = null)

        // Then
        verify(mockFollower).onEnded(null)
    }

    @Test
    fun `M tell the followers once W end() twice`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String,
        @StringForgery fakeOtherResourceId: String
    ) {
        // Given
        val leading = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        testedDetections.join(fakeSignature, mockFollower)

        // When
        leading.detection.end(fakeResourceId)
        leading.detection.end(fakeOtherResourceId)

        // Then
        verify(mockFollower).onEnded(fakeResourceId)
        verifyNoMoreInteractions(mockFollower)
    }

    @Test
    fun `M not tell a capture that stopped waiting W unfollow() + end()`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val leading = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        val following = testedDetections.join(fakeSignature, mockFollower) as InFlightDetections.Joined.Follows
        testedDetections.join(fakeSignature, mockOtherFollower)

        // When
        following.detection.unfollow(mockFollower)
        leading.detection.end(fakeResourceId)

        // Then
        verifyNoInteractions(mockFollower)
        verify(mockOtherFollower).onEnded(fakeResourceId)
    }

    @Test
    fun `M lead again W join() { the running detection ended }`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val first = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        first.detection.end(fakeResourceId)

        // When
        val joined = testedDetections.join(fakeSignature, mockFollower)

        // Then
        val leading = joined as InFlightDetections.Joined.Leads
        assertThat(leading.detection).isNotSameAs(first.detection)
        verifyNoInteractions(mockFollower)
    }

    @Test
    fun `M lead a new detection W join() { the running one is older than the limit }`(
        @LongForgery fakeSignature: Long
    ) {
        // Given
        val lost = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        fakeNowNs += FAKE_MAX_AGE_NS + 1

        // When
        val joined = testedDetections.join(fakeSignature, mockFollower)

        // Then
        val leading = joined as InFlightDetections.Joined.Leads
        assertThat(leading.detection).isNotSameAs(lost.detection)
    }

    @Test
    fun `M follow the new detection W join() { after a lost one was replaced and ended }`(
        @LongForgery fakeSignature: Long,
        @StringForgery fakeResourceId: String
    ) {
        // Given
        val lost = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads
        fakeNowNs += FAKE_MAX_AGE_NS + 1
        val replacement = testedDetections.join(fakeSignature, mockLeader) as InFlightDetections.Joined.Leads

        // When
        lost.detection.end(fakeResourceId)
        val joined = testedDetections.join(fakeSignature, mockFollower)

        // Then
        val following = joined as InFlightDetections.Joined.Follows
        assertThat(following.detection).isSameAs(replacement.detection)
    }

    private companion object {
        const val FAKE_MAX_AGE_NS = 1_000_000L
    }
}
