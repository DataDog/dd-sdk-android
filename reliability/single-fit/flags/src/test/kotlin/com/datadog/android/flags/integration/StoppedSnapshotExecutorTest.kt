/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

// Exercise the production scopes: the stub core runs their callbacks inline and cannot model a dropped task.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.datadog.android.flags.integration

import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.core.internal.ContextProvider
import com.datadog.android.core.internal.CoreFeature
import com.datadog.android.core.internal.SdkFeature
import com.datadog.android.core.internal.persistence.AsyncEventWriteScope
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags._FlagsInternalProxy
import com.datadog.android.flags._FlagsInternalProxy.SnapshotExposureDecision
import com.datadog.android.flags._FlagsInternalProxy.SnapshotExposureDecision.ADMITTED
import com.datadog.android.flags._FlagsInternalProxy.SnapshotExposureDecision.DUPLICATE
import com.datadog.android.flags._FlagsInternalProxy.SnapshotExposureDecision.UNAVAILABLE
import com.datadog.android.flags.integration.SnapshotExposureTest.Snapshot
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.integration.tests.utils.FlagsTelemetryTestFixture
import com.datadog.android.flags.integration.tests.utils.MainLooperTestConfiguration
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.privacy.TrackingConsent
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@ExtendWith(ForgeExtension::class, TestConfigurationExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class StoppedSnapshotExecutorTest {
    private val assignment = Snapshot()
    private val subject = EvaluationContext("subject")
    private val decisions = mutableListOf<SnapshotExposureDecision>()
    private val rejected = AtomicInteger()

    @ParameterizedTest(name = "send={0}, stopBeforeDeadline={1}")
    @CsvSource("false, true", "true, true", "false, false", "true, false")
    fun `M settle a rejected context task once at stop or deadline W admitSnapshotExposure()`(
        send: Boolean,
        stopBeforeDeadline: Boolean,
        forge: Forge
    ) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            val proxy = fixture.client()
            val executor = stoppedExecutor()
            val coreFeature = mock<CoreFeature> { on { contextExecutorService } doReturn executor }
            val contextProvider = mock<ContextProvider>()
            fixture.flagsScope =
                { SdkFeature(coreFeature, contextProvider, it.unwrap<Feature>(), fixture.core.internalLogger) }

            // When
            proxy.admitSnapshotExposure("flag", assignment, subject, send, decisions::add)
            assertThat(rejected.get()).isOne()
            assertThat(decisions).isEmpty()
            if (stopBeforeDeadline) {
                fixture.stubCore.stopFeatures()
                assertThat(decisions).containsExactly(UNAVAILABLE)
            } else {
                fixture.stubCore.advanceTimeBy(4_999)
                assertThat(decisions).isEmpty()
                fixture.stubCore.advanceTimeBy(1)
                assertThat(decisions).containsExactly(UNAVAILABLE)
            }

            // Then
            fixture.stubCore.advanceTimeBy(5_000)
            assertThat(decisions).containsExactly(UNAVAILABLE)
            assertThat(fixture.events(Feature.FLAGS_FEATURE_NAME)).isEmpty()
            if (!stopBeforeDeadline) {
                fixture.flagsScope = { it }
                proxy.admitSnapshotExposure("flag", assignment, subject, false, decisions::add)
                assertThat(decisions).containsExactly(UNAVAILABLE, ADMITTED)
            }
        }
    }

    @Test
    fun `M retain the admitted assignment after a dropped disk handoff W admitSnapshotExposure()`(forge: Forge) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            val proxy = fixture.client()
            val writer = mock<EventBatchWriter>()
            val io =
                AsyncEventWriteScope(
                    stoppedExecutor(),
                    writer,
                    Any(),
                    Feature.FLAGS_FEATURE_NAME,
                    fixture.core.internalLogger
                )
            fixture.flagsScope = { scope ->
                object : FeatureScope by scope {
                    override fun withWriteContext(
                        withFeatureContexts: Set<String>,
                        callback: (DatadogContext, EventWriteScope) -> Unit
                    ) = scope.withContext(withFeatureContexts) { callback(it, io) }
                }
            }

            // When
            proxy.admitSnapshotExposure("flag", assignment, subject, true, decisions::add)
            proxy.admitSnapshotExposure("flag", assignment, subject, false, decisions::add)

            // Then
            assertThat(rejected.get()).isOne()
            assertThat(decisions).containsExactly(ADMITTED, DUPLICATE)
            verifyNoInteractions(writer)
        }
    }

    private fun FlagsTelemetryTestFixture.client(): _FlagsInternalProxy {
        stubCore.setTrackingConsent(TrackingConsent.GRANTED)
        return _FlagsInternalProxy(FlagsClient.Builder(sdkCore = core).build())
    }

    private fun stoppedExecutor(): ThreadPoolExecutor {
        val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue())
        executor.setRejectedExecutionHandler { _, _ ->
            rejected.incrementAndGet()
            throw RejectedExecutionException()
        }
        executor.shutdown()
        return executor
    }

    companion object {
        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> = listOf(MainLooperTestConfiguration())
    }
}
