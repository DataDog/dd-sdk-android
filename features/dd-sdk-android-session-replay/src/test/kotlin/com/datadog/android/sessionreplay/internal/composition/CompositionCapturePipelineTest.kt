/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Bitmap
import androidx.collection.LruCache
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.async.DataQueueHandler
import com.datadog.android.sessionreplay.internal.recorder.Recorder
import com.datadog.android.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.ExecutorService

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CompositionCapturePipelineTest {

    @Mock
    lateinit var mockLegacyRecorder: Recorder

    @Mock
    lateinit var mockCompositionRecorder: Recorder

    @Mock
    lateinit var mockConstructionExecutor: ExecutorService

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockOrchestrator: SnapshotCaptureOrchestrator

    @Mock
    lateinit var mockLifecycle: CompositionCaptureLifecycle

    @Mock
    lateinit var mockCompletionQueue: SnapshotCompletionQueue

    @Mock
    lateinit var mockTextDetector: TextDetector

    @Mock
    lateinit var mockOtherTextDetector: TextDetector

    @Mock
    lateinit var mockTextDetectionExecutor: ExecutorService

    private lateinit var testedPipeline: CompositionCapturePipeline

    @BeforeEach
    fun setUp() {
        testedPipeline = CompositionCapturePipeline(
            mockOrchestrator,
            mockLifecycle,
            mockCompletionQueue,
            mockConstructionExecutor,
            mockInternalLogger
        )
    }

    @Test
    fun `M stop compatibility image passes W stopRecorders + resumeRecorders + stopProcessingRecords`(
        @Mock mockImages: DefaultImageWireframeHelper
    ) {
        // Given
        val tested = CompositionCapturePipeline(
            mockOrchestrator,
            mockLifecycle,
            mockCompletionQueue,
            mockConstructionExecutor,
            mockInternalLogger,
            compatibilityImages = mockImages
        )

        // When
        tested.stopRecorders()
        tested.resumeRecorders()
        tested.stopProcessingRecords()

        // Then
        inOrder(mockImages, mockOrchestrator) {
            verify(mockImages).stopImageSnapshots()
            verify(mockOrchestrator).stop()
            verify(mockOrchestrator).start()
            verify(mockImages).stopImageSnapshots()
            verify(mockOrchestrator).shutdown()
        }
    }

    @Test
    fun `M enqueue embedded resource and request drain W process`(
        @Mock mockQueue: DataQueueHandler,
        @StringForgery identifier: String,
        @StringForgery payload: String
    ) {
        // Given
        testedPipeline = CompositionCapturePipeline(
            mockOrchestrator,
            mockLifecycle,
            mockCompletionQueue,
            mockConstructionExecutor,
            mockInternalLogger,
            resourceDataQueueHandler = mockQueue
        )
        val data = payload.toByteArray()

        // When
        testedPipeline.process(identifier, data, null)

        // Then
        inOrder(mockQueue) {
            verify(mockQueue).addResourceItemFromEmbeddedContent(identifier, data, null)
            verify(mockQueue).tryToConsumeItems()
        }
    }

    @Test
    fun `M preserve reusable glyphs through pause and clear them on disposal W lifecycle`() {
        // Given
        val rawCache = LruCache<Long, String>(1)
        val testedResources = DefaultCompositionTextResources(rawCache)
        val fakeKey = CompositionTextResourceKey()
        val stubPixels: Bitmap = mock()
        whenever(stubPixels.width).thenReturn(1)
        whenever(stubPixels.height).thenReturn(1)
        whenever(stubPixels.config).thenReturn(Bitmap.Config.ARGB_8888)
        testedResources.registerCapture(fakeKey, stubPixels)
        rawCache.put(1L, "glyph")
        testedResources.onTextResolved(stubPixels, 1L)
        val testedPipeline = CompositionCapturePipeline(
            mock(),
            mock(),
            mock(),
            mockConstructionExecutor,
            mockInternalLogger,
            textResources = testedResources
        )

        // When + Then
        testedPipeline.stopRecorders()
        testedPipeline.resumeRecorders()
        assertThat(testedResources.findResourceId(fakeKey)).isEqualTo("glyph")
        testedPipeline.stopProcessingRecords()
        assertThat(testedResources.findResourceId(fakeKey)).isNull()
    }

    @Test
    fun `M select only legacy pipeline W create { flag disabled }`() {
        // Given
        var fakeCompositionConstructions = 0
        val testedSelector = CapturePipelineSelector(
            compositionEnabled = false,
            legacyFactory = { mockLegacyRecorder },
            compositionFactory = {
                fakeCompositionConstructions++
                mockCompositionRecorder
            }
        )

        // When
        val result = testedSelector.create()

        // Then
        assertThat(result).isSameAs(mockLegacyRecorder)
        assertThat(fakeCompositionConstructions).isZero()
        verifyNoInteractions(mockCompositionRecorder)
    }

    @Test
    fun `M select only composition pipeline W create { flag enabled }`() {
        // Given
        var fakeLegacyConstructions = 0
        val testedSelector = CapturePipelineSelector(
            compositionEnabled = true,
            legacyFactory = {
                fakeLegacyConstructions++
                mockLegacyRecorder
            },
            compositionFactory = { mockCompositionRecorder }
        )

        // When
        val result = testedSelector.create()

        // Then
        assertThat(result).isSameAs(mockCompositionRecorder)
        assertThat(fakeLegacyConstructions).isZero()
        verifyNoInteractions(mockLegacyRecorder)
    }

    @Test
    fun `M retain selected pipeline W registerCallbacks() { repeated recording cycles }`(
        @IntForgery(min = 1, max = 5) fakeRecordingCycles: Int
    ) {
        // Given
        var fakeCompositionConstructions = 0
        val testedRecorder = CapturePipelineSelector(
            compositionEnabled = false,
            legacyFactory = { mockLegacyRecorder },
            compositionFactory = {
                fakeCompositionConstructions++
                mockCompositionRecorder
            }
        ).create()

        // When
        repeat(fakeRecordingCycles) {
            testedRecorder.registerCallbacks()
            testedRecorder.stopProcessingRecords()
            testedRecorder.resumeRecorders()
            testedRecorder.stopRecorders()
            testedRecorder.unregisterCallbacks()
        }

        // Then
        verify(mockLegacyRecorder, times(fakeRecordingCycles)).registerCallbacks()
        verify(mockLegacyRecorder, times(fakeRecordingCycles)).stopProcessingRecords()
        verify(mockLegacyRecorder, times(fakeRecordingCycles)).resumeRecorders()
        verify(mockLegacyRecorder, times(fakeRecordingCycles)).stopRecorders()
        verify(mockLegacyRecorder, times(fakeRecordingCycles)).unregisterCallbacks()
        assertThat(fakeCompositionConstructions).isZero()
    }

    @Test
    fun `M keep composition state isolated W registerCallbacks() { create multiple pipelines }`(
        @IntForgery(min = 2, max = 5) fakePipelineCount: Int
    ) {
        // Given
        val testedSelector = CapturePipelineSelector(
            compositionEnabled = true,
            legacyFactory = { mock() },
            compositionFactory = { StatefulRecorder() }
        )
        val fakeRecorders = List(fakePipelineCount) { testedSelector.create() as StatefulRecorder }

        // When
        fakeRecorders.first().registerCallbacks()

        // Then
        assertThat(fakeRecorders.first().callbacksRegistered).isTrue()
        assertThat(fakeRecorders.drop(1)).allMatch { !it.callbacksRegistered }
    }

    @Test
    fun `M register lifecycle callbacks W registerCallbacks()`() {
        // When
        testedPipeline.registerCallbacks()

        // Then
        verify(mockLifecycle).registerCallbacks()
    }

    @Test
    fun `M start orchestration before capture lifecycle W resumeRecorders()`() {
        // When
        testedPipeline.resumeRecorders()

        // Then
        inOrder(mockOrchestrator, mockLifecycle) {
            verify(mockOrchestrator).start()
            verify(mockLifecycle).start()
        }
    }

    @Test
    fun `M stop capture lifecycle before orchestration W stopRecorders()`() {
        // When
        testedPipeline.stopRecorders()

        // Then
        inOrder(mockLifecycle, mockOrchestrator) {
            verify(mockLifecycle).stop()
            verify(mockOrchestrator).stop()
        }
    }

    @Test
    fun `M shut down orchestration and processing in order W stopProcessingRecords()`() {
        // When
        testedPipeline.stopProcessingRecords()

        // Then
        inOrder(mockOrchestrator, mockConstructionExecutor, mockCompletionQueue) {
            verify(mockOrchestrator).shutdown()
            verify(mockConstructionExecutor).shutdownNow()
            verify(mockCompletionQueue).stop()
        }
    }

    @Test
    fun `M release the text detector after processing is shut down W stopProcessingRecords()`() {
        // Given
        val testedPipelineWithDetector = createPipeline(mockTextDetector)

        // When
        testedPipelineWithDetector.stopProcessingRecords()

        // Then
        inOrder(mockOrchestrator, mockConstructionExecutor, mockCompletionQueue, mockTextDetector) {
            verify(mockOrchestrator).shutdown()
            verify(mockConstructionExecutor).shutdownNow()
            verify(mockCompletionQueue).stop()
            verify(mockTextDetector).release()
        }
    }

    @Test
    fun `M shut down the text detection executor after the release W stopProcessingRecords()`() {
        // Given
        val testedPipelineWithDetector = createPipeline(mockTextDetector, mockTextDetectionExecutor)

        // When
        testedPipelineWithDetector.stopProcessingRecords()

        // Then
        inOrder(mockTextDetector, mockTextDetectionExecutor) {
            verify(mockTextDetector).release()
            verify(mockTextDetectionExecutor).shutdown()
        }
        verify(mockTextDetectionExecutor, never()).shutdownNow()
    }

    @Test
    fun `M shut down the text detection executor W stopProcessingRecords() {the release throws}`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        whenever(mockTextDetector.release()) doThrow IllegalStateException(fakeMessage)
        val testedPipelineWithDetector = createPipeline(mockTextDetector, mockTextDetectionExecutor)

        // When
        testedPipelineWithDetector.stopProcessingRecords()

        // Then
        verify(mockTextDetectionExecutor).shutdown()
    }

    @Test
    fun `M not stop the text detection executor W stopRecorders() + unregisterCallbacks()`() {
        // Given
        val testedPipelineWithDetector = createPipeline(mockTextDetector, mockTextDetectionExecutor)

        // When
        testedPipelineWithDetector.stopRecorders()
        testedPipelineWithDetector.unregisterCallbacks()

        // Then
        verifyNoInteractions(mockTextDetectionExecutor)
    }

    @Test
    fun `M not release the text detector W stopRecorders() + unregisterCallbacks()`() {
        // Given
        val testedPipelineWithDetector = createPipeline(mockTextDetector)

        // When
        testedPipelineWithDetector.stopRecorders()
        testedPipelineWithDetector.unregisterCallbacks()

        // Then
        verifyNoInteractions(mockTextDetector)
    }

    @Test
    fun `M release only its own text detector W stopProcessingRecords() {two pipelines}`() {
        // Given
        val testedPipelineWithDetector = createPipeline(mockTextDetector)
        createPipeline(mockOtherTextDetector)

        // When
        testedPipelineWithDetector.stopProcessingRecords()

        // Then
        verify(mockTextDetector).release()
        verifyNoInteractions(mockOtherTextDetector)
    }

    @Test
    fun `M release the text detector for each pipeline W stopProcessingRecords() {shared detector}`() {
        // Given
        val firstPipeline = createPipeline(mockTextDetector)
        val secondPipeline = createPipeline(mockTextDetector)

        // When
        firstPipeline.stopProcessingRecords()
        secondPipeline.stopProcessingRecords()

        // Then
        verify(mockTextDetector, times(2)).release()
    }

    @Test
    fun `M log and not throw W stopProcessingRecords() {releasing the text detector throws}`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val fakeException = IllegalStateException(fakeMessage)
        whenever(mockTextDetector.release()) doThrow fakeException
        val testedPipelineWithDetector = createPipeline(mockTextDetector)

        // When
        assertDoesNotThrow { testedPipelineWithDetector.stopProcessingRecords() }

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            CompositionCapturePipeline.TEXT_DETECTOR_RELEASE_FAILED_MESSAGE,
            throwable = fakeException,
            onlyOnce = true
        )
    }

    @Test
    fun `M log and not throw W stopProcessingRecords() {the text detector lacks release()}`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val fakeError = AbstractMethodError(fakeMessage)
        whenever(mockTextDetector.release()) doThrow fakeError
        val testedPipelineWithDetector = createPipeline(mockTextDetector)

        // When
        assertDoesNotThrow { testedPipelineWithDetector.stopProcessingRecords() }

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            CompositionCapturePipeline.TEXT_DETECTOR_RELEASE_FAILED_MESSAGE,
            throwable = fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M unregister lifecycle callbacks W unregisterCallbacks()`() {
        // When
        testedPipeline.unregisterCallbacks()

        // Then
        verify(mockLifecycle).unregisterCallbacks()
    }

    @Test
    fun `M request a generation W requestCapture { embedded content slots requested }`(
        @StringForgery fakeSlotIds: Set<String>
    ) {
        // When
        testedPipeline.requestCapture(fakeSlotIds)

        // Then
        verify(mockOrchestrator).requestCapture()
        verifyNoInteractions(mockLifecycle, mockCompletionQueue)
    }

    @Test
    fun `M delegate request coalescing to orchestration W requestCapture { repeated requests }`(
        @StringForgery fakeSlotIds: Set<String>,
        @IntForgery(min = 2, max = 10) fakeRequestCount: Int
    ) {
        // When
        repeat(fakeRequestCount) { testedPipeline.requestCapture(fakeSlotIds) }

        // Then
        verify(mockOrchestrator, times(fakeRequestCount)).requestCapture()
    }

    @Test
    fun `M not request a generation W requestCapture { no embedded content slots }`() {
        // When
        testedPipeline.requestCapture(emptySet())

        // Then
        verifyNoInteractions(mockOrchestrator)
    }

    private fun createPipeline(
        textDetector: TextDetector,
        textDetectionExecutor: ExecutorService? = null
    ) = CompositionCapturePipeline(
        orchestrator = mockOrchestrator,
        lifecycle = mockLifecycle,
        completionQueue = mockCompletionQueue,
        constructionExecutor = mockConstructionExecutor,
        internalLogger = mockInternalLogger,
        textDetector = textDetector,
        textDetectionExecutor = textDetectionExecutor
    )

    private class StatefulRecorder : Recorder {
        var callbacksRegistered = false

        override fun registerCallbacks() {
            callbacksRegistered = true
        }

        override fun unregisterCallbacks() = Unit

        override fun stopProcessingRecords() = Unit

        override fun resumeRecorders() = Unit

        override fun requestCapture(slotIds: Set<String>) = Unit

        override fun onViewTransition() = Unit

        override fun stopRecorders() = Unit
    }
}
