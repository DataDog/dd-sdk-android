/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.benchmark.sample.config

import android.os.Bundle
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
class BenchmarkConfigTest {

    @Mock
    private lateinit var mockedBundle: Bundle

    @Test
    fun `M build correct config W resolve bundle {scenario = 'sr', run = 'baseline'}`() {
        whenever(mockedBundle.getString("synthetics.benchmark.scenario")).thenReturn("sr")
        whenever(mockedBundle.getString("synthetics.benchmark.run")).thenReturn("baseline")

        val config = BenchmarkConfig.resolveSyntheticsBundle(mockedBundle)
        Assertions.assertThat(config.scenario).isEqualTo(SyntheticsScenario.SessionReplay)
        Assertions.assertThat(config.run).isEqualTo(SyntheticsRun.Baseline)
    }

    @Test
    fun `M build correct config W resolve bundle {scenario = 'sr', run = 'instrumented'}`() {
        whenever(mockedBundle.getString("synthetics.benchmark.scenario")).thenReturn("sr")
        whenever(mockedBundle.getString("synthetics.benchmark.run")).thenReturn("instrumented")

        val config = BenchmarkConfig.resolveSyntheticsBundle(mockedBundle)
        Assertions.assertThat(config.scenario).isEqualTo(SyntheticsScenario.SessionReplay)
        Assertions.assertThat(config.run).isEqualTo(SyntheticsRun.Instrumented)
    }

    @Test
    fun `M build correct config W resolve bundle {scenario = 'sr_compose', run = 'instrumented'}`() {
        whenever(mockedBundle.getString("synthetics.benchmark.scenario")).thenReturn("sr_compose")
        whenever(mockedBundle.getString("synthetics.benchmark.run")).thenReturn("instrumented")

        val config = BenchmarkConfig.resolveSyntheticsBundle(mockedBundle)
        Assertions.assertThat(config.scenario).isEqualTo(SyntheticsScenario.SessionReplayCompose)
        Assertions.assertThat(config.run).isEqualTo(SyntheticsRun.Instrumented)
    }

    @Test
    fun `M build correct config W resolve bundle {scenario = 'timeseries', run = 'instrumented'}`() {
        // Given
        whenever(mockedBundle.getString("synthetics.benchmark.scenario")).thenReturn("timeseries")
        whenever(mockedBundle.getString("synthetics.benchmark.run")).thenReturn("instrumented")

        // When
        val config = BenchmarkConfig.resolveSyntheticsBundle(mockedBundle)

        // Then
        Assertions.assertThat(config.scenario).isEqualTo(SyntheticsScenario.Timeseries)
        Assertions.assertThat(config.run).isEqualTo(SyntheticsRun.Instrumented)
    }

    @Test
    fun `M build correct config W resolve bundle {scenario = 'sr_feed', pipeline = 'composition', macrobenchmark}`() {
        whenever(mockedBundle.getString("synthetics.benchmark.scenario")).thenReturn("sr_feed")
        whenever(mockedBundle.getString("synthetics.benchmark.run")).thenReturn("instrumented")
        whenever(mockedBundle.getString("synthetics.benchmark.sr_pipeline")).thenReturn("composition")
        whenever(mockedBundle.getString("synthetics.benchmark.macrobenchmark")).thenReturn("true")

        val config = BenchmarkConfig.resolveSyntheticsBundle(mockedBundle)
        Assertions.assertThat(config.scenario).isEqualTo(SyntheticsScenario.SessionReplayFeed)
        Assertions.assertThat(config.sessionReplayPipeline).isEqualTo(SessionReplayPipeline.Composition)
        Assertions.assertThat(config.isMacrobenchmark).isTrue()
    }

    @Test
    fun `M build correct config W resolve bundle {scenario = 'sr_compose_feed', pipeline = 'legacy'}`() {
        whenever(mockedBundle.getString("synthetics.benchmark.scenario")).thenReturn("sr_compose_feed")
        whenever(mockedBundle.getString("synthetics.benchmark.sr_pipeline")).thenReturn("legacy")

        val config = BenchmarkConfig.resolveSyntheticsBundle(mockedBundle)
        Assertions.assertThat(config.scenario).isEqualTo(SyntheticsScenario.SessionReplayComposeFeed)
        Assertions.assertThat(config.sessionReplayPipeline).isEqualTo(SessionReplayPipeline.Legacy)
        Assertions.assertThat(config.isMacrobenchmark).isFalse()
    }

    @Test
    fun `M default to the legacy pipeline outside macrobenchmark W resolve bundle {no pipeline extras}`() {
        whenever(mockedBundle.getString("synthetics.benchmark.scenario")).thenReturn("sr")
        whenever(mockedBundle.getString("synthetics.benchmark.run")).thenReturn("instrumented")

        val config = BenchmarkConfig.resolveSyntheticsBundle(mockedBundle)
        Assertions.assertThat(config.sessionReplayPipeline).isEqualTo(SessionReplayPipeline.Legacy)
        Assertions.assertThat(config.isMacrobenchmark).isFalse()
    }

    @Test
    fun `M build empty config W resolve invalid bundle`() {
        whenever(mockedBundle.getString("synthetics.benchmark.scenario")).thenReturn("")
        whenever(mockedBundle.getString("synthetics.benchmark.run")).thenReturn("")

        val config = BenchmarkConfig.resolveSyntheticsBundle(mockedBundle)
        Assertions.assertThat(config.scenario).isEqualTo(null)
        Assertions.assertThat(config.run).isEqualTo(null)
    }
}
