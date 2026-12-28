/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.sessionreplay.integration

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.feature.RejectionAwareCallback
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.api.storage.datastore.DataStoreWriteCallback
import com.datadog.android.core.internal.persistence.Deserializer
import com.datadog.android.core.persistence.Serializer
import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.internal.async.RecordedDataQueueHandler
import com.datadog.android.sessionreplay.internal.composition.CompositionCapturePipeline
import com.datadog.android.sessionreplay.internal.embedded.EmbeddedContentEvent
import com.datadog.android.sessionreplay.internal.embedded.EmbeddedContentReceiver
import com.datadog.android.sessionreplay.internal.embedded.EmbeddedContentSlotRegistry
import com.datadog.android.sessionreplay.internal.processor.EnrichedResource
import com.datadog.android.sessionreplay.internal.processor.RecordedDataProcessor
import com.datadog.android.sessionreplay.internal.processor.ResourceProcessor
import com.datadog.android.sessionreplay.internal.processor.RumContextDataHandler
import com.datadog.android.sessionreplay.internal.recorder.SessionReplayRecorder
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageWorkExecutor
import com.datadog.android.sessionreplay.internal.resources.ResourceDataStoreManager
import com.datadog.android.sessionreplay.internal.storage.SessionReplayResourcesWriter
import com.datadog.android.sessionreplay.internal.utils.RumContextProvider
import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.quality.Strictness
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class EncodedResourceIngressTest {
    @AfterEach fun cleanup() { Mockito.framework().clearInlineMocks() }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M bound ingress and drain accepted resources W receive { persistence held }`(composition: Boolean) {
        // Given
        val tested = Scenario(composition)

        // When
        tested.submitTo(1025)
        tested.assertRetained(buffered = 961, writes = 64)
        tested.submitTo(2049)

        // Then
        tested.assertRetained(buffered = 1024, writes = 64)
        tested.finish(1088)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M keep images progressing W receive { image jobs precede byte-limited ingress }`(composition: Boolean) {
        // Given
        val tested = Scenario(
            composition,
            payloadBytes = 64 * 1024,
            byteBudget = 256L * 1024,
            resourceLimit =
                128L * 1024
        )
        tested.queueImages()

        // When
        tested.submitTo(3)

        // Then
        tested.assertRetained(buffered = 2, writes = 0)
        tested.finish(66)
        tested.submitTo(4)
        tested.finish(67)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M promote a shared buffered ID W receive { all jobs held by images }`(composition: Boolean) {
        // Given
        val tested = Scenario(composition)
        tested.queueImages(sharedIdentifier = true)

        // When
        tested.submitTo(1)

        // Then
        tested.assertRetained(buffered = 1, writes = 0)
        tested.finish(64)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M release buffered resources W stop { context not yet persisted }`(shutdown: Boolean) {
        // Given
        val tested = Scenario(composition = true)
        tested.submitTo(1025)

        // When
        tested.stop(shutdown)

        // Then
        tested.assertReleased()
    }

    private class Scenario(
        composition: Boolean,
        private val payloadBytes: Int = 32 * 1024,
        byteBudget: Long = 64L * 1024 * 1024,
        resourceLimit: Long = 10L * 1024 * 1024
    ) {
        private val logger: InternalLogger = mock()
        private val pending = ArrayDeque<() -> Unit>()
        private var submitted = 0
        private var persisted = 0
        private val clock: TimeProvider = mock {
            on { getDeviceTimestampMillis() } doReturn 1_000_000L
            on { getDeviceElapsedTimeNanos() } doReturn 0L
        }
        private val rum = SessionReplayRumContext(
            "00000000-0000-4000-8000-000000000001",
            "00000000-0000-4000-8000-000000000002",
            "00000000-0000-4000-8000-000000000003"
        )
        private val rumProvider = object : RumContextProvider { override fun getRumContext() = rum }
        private val context: DatadogContext = mock {
            on { featuresContext } doReturn mapOf(
                Feature.RUM_FEATURE_NAME to mapOf(
                    FeatureContextKeys.RUM_CONTEXT to
                        RumContext(applicationId = rum.applicationId, sessionId = rum.sessionId, viewId = rum.viewId)
                )
            )
        }
        private val batch = object : EventBatchWriter {
            override fun write(event: RawBatchEvent, batchMetadata: ByteArray?, eventType: EventType): Boolean {
                persisted++
                return true
            }
        }
        private var finishHashLoad: () -> Unit = {}
        private val dataStore = object : DataStoreHandler {
            override fun <T : Any> setValue(
                key: String,
                data: T,
                version: Int,
                callback: DataStoreWriteCallback?,
                serializer: Serializer<T>
            ) { callback?.onSuccess() }
            override fun <T : Any> value(
                key: String,
                version: Int?,
                callback: DataStoreReadCallback<T>,
                deserializer: Deserializer<String, T>
            ) { finishHashLoad = { callback.onSuccess(null) } }
            override fun removeValue(key: String, callback: DataStoreWriteCallback?) { callback?.onSuccess() }
            override fun clearAllData() = Unit
        }
        private val scope: FeatureScope = mock {
            on { dataStore } doReturn this@Scenario.dataStore
            on { withWriteContext(any(), any()) } doAnswer { invocation ->
                val callback = invocation.getArgument<(DatadogContext, EventWriteScope) -> Unit>(1)
                callback(context) { write ->
                    if (pending.size < 1024) {
                        pending.add { write(batch) }
                    } else {
                        (write as? RejectionAwareCallback)?.onRejected()
                    }
                }
            }
        }
        private val core: FeatureSdkCore = mock {
            on { timeProvider } doReturn clock
            on { internalLogger } doReturn logger
            on { getFeature(any()) } doReturn scope
        }
        private val hashes = ResourceDataStoreManager(core, mock(), mock())
        private val loop = ReplayTestScheduler()
        private val worker = ReplayImageWorker(loop, 0)
        private val budget = ImageWorkExecutor(worker, byteBudget, resourceLimit)
        private val writer = SessionReplayResourcesWriter(core, budget)
        private val processor =
            RecordedDataProcessor(hashes, writer, mock(), mock(), clock, mock(), nodeFlattener = mock())
        private val executor: ExecutorService = mock {
            on { execute(any()) } doAnswer { it.getArgument<Runnable>(0).run() }
        }
        private val queue = RecordedDataQueueHandler(
            processor,
            RumContextDataHandler(rumProvider, clock, logger),
            logger,
            executor,
            ConcurrentLinkedQueue(),
            clock,
            telemetrySampleRate = 0f
        )
        private val ingress: ResourceProcessor = when {
            composition -> CompositionCapturePipeline(
                mock(),
                mock(),
                mock(),
                mock(),
                logger,
                resourceDataQueueHandler = queue
            )
            else -> SessionReplayRecorder(
                appContext = mock(),
                textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
                imagePrivacy = ImagePrivacy.MASK_ALL,
                customOptionSelectorDetectors = emptyList(),
                windowInspector = mock(),
                windowCallbackInterceptor = mock(),
                sessionReplayLifecycleCallback = mock(),
                viewOnDrawInterceptor = mock(),
                recordedDataQueueHandler = queue,
                resourceResolver = mock(),
                uiHandler = mock(),
                internalLogger = logger,
                embeddedContentSlotRegistry = EmbeddedContentSlotRegistry()
            )
        }
        private val receiver = EmbeddedContentReceiver(
            rumProvider,
            { mock() },
            { ingress },
            { true },
            { Executor { it.run() } },
            {},
            EmbeddedContentSlotRegistry(),
            logger
        )

        fun submitTo(count: Int) {
            while (submitted < count) {
                val id = submitted++
                val svg = "<svg data-resource-id=\"$id\" " +
                    "xmlns=\"http://www.w3.org/2000/svg\" width=\"1\" height=\"1\"/>"
                receiver.receive(
                    EmbeddedContentEvent.Resource(
                        id.toString(16).padStart(32, '0'),
                        svg.padEnd(payloadBytes).toByteArray(),
                        "image/svg+xml"
                    )
                )
            }
        }
        fun assertRetained(buffered: Int, writes: Int) {
            println(
                "ingress submitted=$submitted buffered=${budget.bufferedResourceCount} " +
                    "jobs=${budget.admittedWorkCount} bytes=${budget.retainedEncodedBytes}"
            )
            assertThat(queue.recordedDataQueue).isEmpty()
            assertThat(budget.bufferedResourceCount).isEqualTo(buffered)
            assertThat(pending).hasSize(writes)
            assertThat(budget.admittedWorkCount).isEqualTo(64)
            assertThat(budget.retainedEncodedBytes).isEqualTo((buffered + writes) * payloadBytes.toLong())
            assertThat(budget.retainedEncodedBytes).isLessThanOrEqualTo(budget.maxEncodedBytes)
        }

        fun queueImages(sharedIdentifier: Boolean = false) {
            val owner = budget.owner()
            repeat(64) { id ->
                val reservation = checkNotNull(owner.reserve())
                reservation.awaitCompletion { complete ->
                    reservation.execute({
                        val identifier = if (sharedIdentifier && id == 0) "0".padStart(32, '0') else "image-$id"
                        writer.writeImage(EnrichedResource(ByteArray(payloadBytes), identifier)) {
                            assertThat(it).isTrue()
                            complete()
                        }
                    }, { complete() })
                }
            }
        }

        fun finish(expected: Int) {
            val loaded = finishHashLoad
            finishHashLoad = {}
            loaded()
            while (pending.isNotEmpty() || loop.pending > 0) {
                loop.drain()
                while (pending.isNotEmpty()) pending.removeFirst()()
            }
            assertThat(persisted).isEqualTo(expected)
            assertReleased()
            loop.drain()
            assertThat(loop.pending).isZero()
            assertThat(persisted).isEqualTo(expected)
        }

        fun stop(shutdown: Boolean) {
            if (shutdown) {
                budget.shutdown()
            } else {
                writer.stop()
            }
            while (pending.isNotEmpty()) pending.removeFirst()()
            loop.drain()
        }

        fun assertReleased() {
            assertThat(pending).isEmpty()
            assertThat(loop.pending).isZero()
            assertThat(queue.recordedDataQueue).isEmpty()
            assertThat(budget.bufferedResourceCount).isZero()
            assertThat(budget.retainedEncodedBytes).isZero()
            assertThat(budget.admittedWorkCount).isZero()
        }
    }
}
