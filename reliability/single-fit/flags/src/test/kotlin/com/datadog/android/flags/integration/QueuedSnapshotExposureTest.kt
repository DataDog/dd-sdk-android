/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration

import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteSubmission
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScopeWithSubmissionResult
import com.datadog.android.flags.ExperimentationOptOutMode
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
import com.datadog.android.flags.model.FlagSnapshotFeature
import com.datadog.android.privacy.TrackingConsent
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@ExtendWith(ForgeExtension::class, TestConfigurationExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class QueuedSnapshotExposureTest {
    private val context = EvaluationContext("subject")
    private val flag = Snapshot()
    private val decisions = mutableListOf<SnapshotExposureDecision>()

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M follow queued consent W admitSnapshotExposure()`(send: Boolean, forge: Forge) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            val proxy = fixture.client()
            val scope = fixture.pause()
            fixture.stubCore.setTrackingConsent(TrackingConsent.NOT_GRANTED)

            // When
            scope.contexts.add { fixture.stubCore.setTrackingConsent(TrackingConsent.GRANTED) }
            proxy.admitSnapshotExposure("key", flag, context, send, decisions::add)
            scope.contexts.add { fixture.stubCore.setTrackingConsent(TrackingConsent.NOT_GRANTED) }
            proxy.admitSnapshotExposure("next", flag, context, send, decisions::add)
            assertThat(decisions).isEmpty()
            scope.drain()

            // Then
            assertThat(decisions).containsExactly(ADMITTED, UNAVAILABLE)
            assertThat(scope.writeContexts).isEqualTo(if (send) 2 else 0)
            assertThat(scope.disk).hasSize(if (send) 1 else 0)
            assertThat(fixture.events(Feature.FLAGS_FEATURE_NAME)).isEmpty()
        }
    }

    @Test
    fun `M capture the assignment and hand off one write W admitSnapshotExposure() from a context callback`(
        forge: Forge
    ) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            val proxy = fixture.client()
            val scope = fixture.pause()
            val destinations = mutableListOf("EXPOSURE")
            val features = mutableListOf(FlagSnapshotFeature("price", 2.5, destinations))
            val snapshot = Snapshot(features = features)
            val attributes = mutableMapOf("plan" to "original")

            // When
            scope.withContext {
                proxy.admitSnapshotExposure("key", snapshot, EvaluationContext("", attributes), true, decisions::add)
                assertThat(decisions).isEmpty()
                snapshot.serialId = 42
                attributes.clear()
                features.clear()
                destinations.clear()
            }
            scope.drain()

            // Then
            assertThat(decisions).containsExactly(ADMITTED)
            assertThat(scope.writeContexts).isOne()
            assertThat(fixture.events(Feature.FLAGS_FEATURE_NAME)).isEmpty()
            scope.disk.single().invoke()
            val event = fixture.events(Feature.FLAGS_FEATURE_NAME).single()
            assertThat(event["serial_id"].asLong).isZero()
            assertThat(event.has("features")).isTrue()
            assertThat(event["features"].asJsonObject["price"].asDouble).isEqualTo(2.5)
            val subjectAttributes = event["subject"].asJsonObject["attributes"].asJsonObject
            assertThat(subjectAttributes.keySet()).containsExactly("plan")
            assertThat(subjectAttributes["plan"].asString).isEqualTo("original")
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["timeout", "restart", "missing", "reject", "no writer"])
    fun `M preserve admission after unavailable scope W admitSnapshotExposure()`(failure: String, forge: Forge) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            val proxy = fixture.client()
            val scope = fixture.pause()
            scope.reject = failure == "reject"
            scope.noWriter = failure == "no writer"
            if (failure == "missing") fixture.flagsScope = { null }

            // When
            proxy.admitSnapshotExposure("key", flag, context, true, decisions::add)
            if (failure == "restart") fixture.restartFlags()
            if (failure == "no writer") scope.drain()
            if (failure == "timeout") {
                assertThat(decisions).isEmpty()
            } else {
                assertThat(decisions).containsExactly(UNAVAILABLE)
            }
            fixture.stubCore.advanceTimeBy(10_000)
            scope.drain()

            // Then
            assertThat(decisions).containsExactly(UNAVAILABLE)
            assertThat(scope.disk).isEmpty()
            fixture.flagsScope = { it }
            if (failure == "restart") {
                proxy.admitSnapshotExposure("key", flag, context, true, decisions::add)
                assertThat(decisions).containsExactly(UNAVAILABLE, UNAVAILABLE)
            }
            fixture.client().admitSnapshotExposure("key", flag, context, false, decisions::add)
            assertThat(decisions.last()).isEqualTo(ADMITTED)
            assertThat(fixture.events(Feature.FLAGS_FEATURE_NAME)).isEmpty()
        }
    }

    @Test
    fun `M share one admission for concurrent callers W admitSnapshotExposure()`(forge: Forge) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            val proxy = fixture.client()
            val scope = fixture.pause()
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)

            // When
            try {
                val requests = List(2) {
                    pool.submit {
                        start.await()
                        proxy.admitSnapshotExposure("key", flag, context, true, decisions::add)
                    }
                }
                start.countDown()
                requests.forEach { it.get(5, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }
            scope.drain()

            // Then
            assertThat(decisions).containsExactly(ADMITTED, DUPLICATE)
            assertThat(scope.disk).hasSize(1)
            fixture.stubCore.advanceTimeBy(10_000)
            assertThat(decisions).hasSize(2)
        }
    }

    @Test
    fun `M decline excess pending work and release every slot W admitSnapshotExposure()`(forge: Forge) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            val proxy = fixture.client()
            val scope = fixture.pause()

            // When
            repeat(256) { proxy.admitSnapshotExposure("key", flag, context, false, decisions::add) }
            proxy.admitSnapshotExposure("overflow", flag, context, false, decisions::add)
            val first = decisions.toList()
            scope.drain()
            proxy.admitSnapshotExposure("overflow", flag, context, false, decisions::add)
            scope.drain()

            // Then
            assertThat(first).containsExactly(UNAVAILABLE)
            assertThat(decisions).hasSize(258)
            assertThat(decisions.count { it == ADMITTED }).isEqualTo(2)
            assertThat(decisions.count { it == DUPLICATE }).isEqualTo(255)
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M settle remaining requests when one completion throws W stopFeatures()`(checked: Boolean, forge: Forge) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            val proxy = fixture.client()
            val scope = fixture.pause()
            val failure = if (checked) IOException("callback") else IllegalStateException("callback")
            proxy.admitSnapshotExposure("first", flag, context, true) { throw failure }
            proxy.admitSnapshotExposure("second", flag, context, true, decisions::add)

            // When
            assertThatCode(fixture.stubCore::stopFeatures).doesNotThrowAnyException()
            scope.drain()

            // Then
            assertThat(decisions).containsExactly(UNAVAILABLE)
            assertThat(scope.disk).isEmpty()
        }
    }

    @Test
    fun `M propagate a completion Error W admitSnapshotExposure()`(forge: Forge) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            val proxy = fixture.client()
            val error = AssertionError("callback")

            // When + Then
            assertThatThrownBy {
                proxy.admitSnapshotExposure("key", flag, null, true) { throw error }
            }.isSameAs(error)
        }
    }

    @Test
    fun `M recheck the captured subject W admitSnapshotExposure() after a context change`(forge: Forge) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            fixture.stubCore.setTrackingConsent(TrackingConsent.GRANTED)
            val client = FlagsClient.Builder(sdkCore = fixture.core)
                .experimentationOptOutMode(ExperimentationOptOutMode.IMMEDIATE).build()
            client.setEvaluationContext(context)
            val proxy = _FlagsInternalProxy(client)
            val scope = fixture.pause()

            // When
            proxy.admitSnapshotExposure("key", flag, context, true, decisions::add)
            client.setEvaluationContext(EvaluationContext("another subject"))
            scope.drain()
            client.setEvaluationContext(context)
            proxy.admitSnapshotExposure("key", flag, context, false, decisions::add)
            scope.drain()

            // Then
            assertThat(decisions).containsExactly(UNAVAILABLE, ADMITTED)
            assertThat(scope.disk).isEmpty()
        }
    }

    @Test
    fun `M preserve the cached assignment after a rejected handoff W admitSnapshotExposure()`(forge: Forge) {
        FlagsTelemetryTestFixture(forge).use { fixture ->
            // Given
            val proxy = fixture.client()
            val scope = fixture.pause()
            proxy.admitSnapshotExposure("key", flag, context, false, decisions::add)
            scope.drain()
            flag.serialId = 1
            scope.rejectWrite = true

            // When
            proxy.admitSnapshotExposure("key", flag, context, true, decisions::add)
            scope.drain()
            flag.serialId = 0
            proxy.admitSnapshotExposure("key", flag, context, false, decisions::add)
            scope.drain()
            flag.serialId = 1
            proxy.admitSnapshotExposure("key", flag, context, false, decisions::add)
            scope.drain()

            // Then
            assertThat(decisions).containsExactly(ADMITTED, UNAVAILABLE, DUPLICATE, ADMITTED)
            assertThat(scope.disk).isEmpty()
        }
    }

    private fun FlagsTelemetryTestFixture.client(): _FlagsInternalProxy {
        stubCore.setTrackingConsent(TrackingConsent.GRANTED)
        return _FlagsInternalProxy(FlagsClient.Builder(sdkCore = core).build())
    }

    private fun FlagsTelemetryTestFixture.pause(): PausedScope =
        PausedScope(stubCore.getFeature(Feature.FLAGS_FEATURE_NAME) as FeatureScopeWithSubmissionResult).also { scope ->
            flagsScope = { scope }
        }

    private class PausedScope(
        private val delegate: FeatureScopeWithSubmissionResult
    ) : FeatureScopeWithSubmissionResult by delegate {
        val contexts = ConcurrentLinkedQueue<() -> Unit>()
        val disk = mutableListOf<() -> Unit>()
        var writeContexts = 0
        var reject = false
        var rejectWrite = false
        var noWriter = false

        override fun withContext(withFeatureContexts: Set<String>, callback: (DatadogContext) -> Unit) {
            contexts.add { delegate.withContext(withFeatureContexts, callback) }
        }

        override fun withContextOrUnavailable(
            withWriter: Boolean,
            callback: (DatadogContext?, EventWriteSubmission?) -> Unit
        ) {
            if (reject) {
                callback(null, null)
                return
            }
            contexts.add {
                if (withWriter) writeContexts++
                delegate.withContextOrUnavailable(withWriter) { context, writer ->
                    callback(
                        context,
                        writer?.takeUnless { noWriter }?.let {
                            EventWriteSubmission { write ->
                                !rejectWrite && disk.add { it.submit(write) }
                            }
                        }
                    )
                }
            }
        }

        fun drain() {
            while (true) (contexts.poll() ?: return).invoke()
        }
    }

    companion object {
        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> = listOf(MainLooperTestConfiguration())
    }
}
