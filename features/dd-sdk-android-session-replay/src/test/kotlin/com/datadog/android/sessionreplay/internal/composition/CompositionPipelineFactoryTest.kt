/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.AutoCompleteTextView
import android.widget.EditText
import androidx.appcompat.widget.AppCompatSpinner
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentityKind
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframeKind
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.SessionReplayInternalCallback
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.TouchPrivacyManager
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedEditTextMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMappingContext
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewData
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapperResult
import com.datadog.android.sessionreplay.internal.embedded.EmbeddedContentSlotRegistry
import com.datadog.android.sessionreplay.internal.processor.EnrichedRecord
import com.datadog.android.sessionreplay.internal.recorder.Recorder
import com.datadog.android.sessionreplay.internal.recorder.TimeBank
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolver
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolverCallback
import com.datadog.android.sessionreplay.internal.resources.ResourceDataStoreManager
import com.datadog.android.sessionreplay.internal.storage.RecordWriter
import com.datadog.android.sessionreplay.internal.storage.ResourcesWriter
import com.datadog.android.sessionreplay.internal.utils.RumContextProvider
import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.sessionreplay.recorder.OptionSelectorDetector
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.Delayed
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CompositionPipelineFactoryTest {

    private lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockInternalCallback: SessionReplayInternalCallback

    @Mock
    lateinit var mockApplication: Application

    @Mock
    lateinit var mockAssetManager: AssetManager

    @Mock
    lateinit var mockTextDetector: TextDetector

    @Mock
    lateinit var mockBoundTextDetector: TextDetector

    @Mock
    lateinit var mockTextDetectionExecutor: ScheduledExecutorService

    @BeforeEach
    fun `set up`() {
        val mockLogger = mock<InternalLogger>()
        val mockClock = mock<TimeProvider>()
        val mockExecutor = mock<ExecutorService>()
        val mockScheduledExecutor = mock<ScheduledExecutorService>()
        mockSdkCore = mock {
            on { internalLogger } doReturn mockLogger
            on { timeProvider } doReturn mockClock
            on { createSingleThreadExecutorService(any()) } doReturn mockExecutor
            on { createScheduledExecutorService(any()) } doReturn mockScheduledExecutor
            on { createScheduledExecutorService("sr-text-detection") } doReturn mockTextDetectionExecutor
        }
        whenever(mockApplication.assets) doReturn mockAssetManager
        whenever(mockTextDetector.withExecutor(any(), any(), any(), any())) doReturn mockBoundTextDetector
    }

    @Test
    fun `M build a composition pipeline W create`() {
        // Given
        val testedFactory = createFactory(dynamicOptimizationEnabled = false)

        // When
        val result = testedFactory.create(
            mock<ResourceDataStoreManager>(),
            mock<ResourcesWriter>(),
            mock<RecordWriter>(),
            mock<RumContextProvider>(),
            mockApplication,
            mock<EmbeddedContentSlotRegistry>()
        )

        // Then
        assertThat(result).isInstanceOf(CompositionCapturePipeline::class.java)
    }

    @Test
    fun `M create dedicated executors W create`() {
        // Given
        val testedFactory = createFactory(dynamicOptimizationEnabled = false)

        // When
        testedFactory.create(
            mock<ResourceDataStoreManager>(),
            mock<ResourcesWriter>(),
            mock<RecordWriter>(),
            mock<RumContextProvider>(),
            mockApplication,
            mock<EmbeddedContentSlotRegistry>()
        )

        // Then
        verify(mockSdkCore).createSingleThreadExecutorService("sr-composition-construction")
        verify(mockSdkCore).createSingleThreadExecutorService("sr-composition-processing")
        argumentCaptor<String> {
            verify(mockSdkCore).createScheduledExecutorService(capture())
            assertThat(firstValue).isEqualTo("sr-composition-expiry")
        }
    }

    @Test
    fun `M queue construction before completion W resumeRecorders()`(
        @Forgery fakeSnapshot: CapturedNativeSnapshot
    ) {
        // Given
        val fakeFixture = ConstructionIsolationFixture(fakeSnapshot)
        fakeFixture.withPipeline { testedPipeline ->
            // When
            testedPipeline.resumeRecorders()
            fakeFixture.runCapture()

            // Then
            assertThat(fakeFixture.fakeConstructionTasks).hasSize(1)
            assertThat(fakeFixture.fakeCompletionTasks).isEmpty()
        }
    }

    @Test
    fun `M queue completion W run() { initial construction finishes }`(
        @Forgery fakeSnapshot: CapturedNativeSnapshot
    ) {
        // Given
        val fakeFixture = ConstructionIsolationFixture(fakeSnapshot)
        fakeFixture.withPipeline { testedPipeline ->
            testedPipeline.resumeRecorders()
            fakeFixture.runCapture()
            val fakeConstructionTask = fakeFixture.fakeConstructionTasks.removeFirst()

            // When
            fakeConstructionTask.run()

            // Then
            assertThat(fakeFixture.fakeCompletionTasks).hasSize(1)
        }
    }

    @Test
    fun `M queue construction W onDraw() { completion remains queued }`(
        @Forgery fakeSnapshot: CapturedNativeSnapshot
    ) {
        // Given
        val fakeFixture = ConstructionIsolationFixture(fakeSnapshot)
        fakeFixture.withPipeline { testedPipeline ->
            fakeFixture.queueFirstCompletion(testedPipeline)
            val fakeDrawListener = fakeFixture.drawListener()

            // When
            fakeDrawListener.onDraw()
            fakeFixture.runCapture()

            // Then
            assertThat(fakeFixture.fakeConstructionTasks).hasSize(1)
            assertThat(fakeFixture.fakeCompletionTasks).hasSize(1)
        }
    }

    @Test
    fun `M retain one completion task W run() { another construction finishes while completion remains queued }`(
        @Forgery fakeSnapshot: CapturedNativeSnapshot
    ) {
        // Given
        val fakeFixture = ConstructionIsolationFixture(fakeSnapshot)
        fakeFixture.withPipeline { testedPipeline ->
            fakeFixture.queueFirstCompletion(testedPipeline)
            fakeFixture.drawListener().onDraw()
            fakeFixture.runCapture()
            val fakeConstructionTask = fakeFixture.fakeConstructionTasks.removeFirst()

            // When
            fakeConstructionTask.run()

            // Then
            assertThat(fakeFixture.fakeCompletionTasks).hasSize(1)
        }
    }

    @Test
    fun `M shut down construction and completion W stopProcessingRecords`() {
        // Given
        val mockConstructionExecutor = mock<ExecutorService>()
        val mockCompletionExecutor = mock<ExecutorService>()
        whenever(mockSdkCore.createSingleThreadExecutorService("sr-composition-construction"))
            .thenReturn(mockConstructionExecutor)
        whenever(mockSdkCore.createSingleThreadExecutorService("sr-composition-processing"))
            .thenReturn(mockCompletionExecutor)
        val testedPipeline = createFactory(dynamicOptimizationEnabled = false)
            .create(
                mock<ResourceDataStoreManager>(),
                mock<ResourcesWriter>(),
                mock<RecordWriter>(),
                mock<RumContextProvider>(),
                mockApplication,
                mock<EmbeddedContentSlotRegistry>()
            )

        // When
        testedPipeline.stopProcessingRecords()

        // Then
        verify(mockConstructionExecutor).shutdownNow()
        verify(mockCompletionExecutor).shutdownNow()
    }

    @Test
    fun `M release the bound text detector W stopProcessingRecords { text detector configured }`() {
        // Given
        val testedPipeline = createFactory(dynamicOptimizationEnabled = false, textDetector = mockTextDetector)
            .create(
                mock<ResourceDataStoreManager>(),
                mock<ResourcesWriter>(),
                mock<RecordWriter>(),
                mock<RumContextProvider>(),
                mockApplication,
                mock<EmbeddedContentSlotRegistry>()
            )

        // When
        testedPipeline.stopProcessingRecords()

        // Then
        verify(mockBoundTextDetector).release()
        verify(mockTextDetector, never()).release()
    }

    @Test
    fun `M give the text detector its core dependencies W create { text detector configured }`() {
        // Given
        val testedFactory = createFactory(dynamicOptimizationEnabled = false, textDetector = mockTextDetector)

        // When
        testedFactory.create(
            mock<ResourceDataStoreManager>(),
            mock<ResourcesWriter>(),
            mock<RecordWriter>(),
            mock<RumContextProvider>(),
            mockApplication,
            mock<EmbeddedContentSlotRegistry>()
        )

        // Then
        verify(mockSdkCore).createScheduledExecutorService("sr-text-detection")
        verify(mockTextDetector).withExecutor(
            mockTextDetectionExecutor,
            mockSdkCore.internalLogger,
            mockSdkCore.timeProvider,
            mockAssetManager
        )
    }

    @Test
    fun `M give each pipeline its own text detector W create { twice, one configuration }`() {
        // Given
        val mockOtherExecutor = mock<ScheduledExecutorService>()
        val mockOtherBoundTextDetector = mock<TextDetector>()
        whenever(mockSdkCore.createScheduledExecutorService("sr-text-detection"))
            .thenReturn(mockTextDetectionExecutor, mockOtherExecutor)
        whenever(mockTextDetector.withExecutor(any(), any(), any(), any()))
            .thenReturn(mockBoundTextDetector, mockOtherBoundTextDetector)
        val testedFactory = createFactory(dynamicOptimizationEnabled = false, textDetector = mockTextDetector)

        // When
        val first = testedFactory.createPipeline()
        val second = testedFactory.createPipeline()
        first.stopProcessingRecords()

        // Then
        verify(mockBoundTextDetector).release()
        verify(mockOtherBoundTextDetector, never()).release()
        second.stopProcessingRecords()
        verify(mockOtherBoundTextDetector).release()
    }

    @Test
    fun `M not create an executor for text detection W create { no text detector }`() {
        // Given
        val testedFactory = createFactory(dynamicOptimizationEnabled = false)

        // When
        testedFactory.createPipeline()

        // Then
        verify(mockApplication, never()).assets
        verify(mockSdkCore, never()).createScheduledExecutorService("sr-text-detection")
    }

    @Test
    fun `M shut down the text detection executor after the release W stopProcessingRecords { text detector }`() {
        // Given
        val testedPipeline = createFactory(dynamicOptimizationEnabled = false, textDetector = mockTextDetector)
            .createPipeline()

        // When
        testedPipeline.stopProcessingRecords()

        // Then
        inOrder(mockBoundTextDetector, mockTextDetectionExecutor) {
            verify(mockBoundTextDetector).release()
            verify(mockTextDetectionExecutor).shutdown()
        }
    }

    @Test
    fun `M shut down the detection executor and log W create { binding has a linkage failure }`() {
        // Given
        whenever(mockTextDetector.withExecutor(any(), any(), any(), any()))
            .thenThrow(NoClassDefFoundError())
        val testedFactory = createFactory(dynamicOptimizationEnabled = false, textDetector = mockTextDetector)

        // When
        val result = testedFactory.createPipeline()

        // Then
        assertThat(result).isInstanceOf(CompositionCapturePipeline::class.java)
        mockSdkCore.internalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            DefaultCompositionPipelineFactory.TEXT_DETECTOR_BIND_FAILED_MESSAGE,
            throwableClass = NoClassDefFoundError::class.java,
            onlyOnce = true
        )
        verify(mockTextDetectionExecutor).shutdown()
        clearInvocations(mockTextDetectionExecutor)
        result.stopProcessingRecords()
        verifyNoInteractions(mockTextDetectionExecutor)
    }

    @Test
    fun `M answer as the detector W textDetectorSizeCheck()`(
        @IntForgery(min = 1) fakeWidth: Int,
        @IntForgery(min = 1) fakeHeight: Int,
        @BoolForgery fakeAnswer: Boolean
    ) {
        // Given
        whenever(mockTextDetector.canDetect(fakeWidth, fakeHeight)) doReturn fakeAnswer
        val testedCheck = DefaultCompositionPipelineFactory.textDetectorSizeCheck(
            mockTextDetector,
            mockSdkCore.internalLogger
        )

        // When / Then
        assertThat(testedCheck(fakeWidth, fakeHeight)).isEqualTo(fakeAnswer)
    }

    @Test
    fun `M accept every size W textDetectorSizeCheck() {no detector}`(
        @IntForgery(min = 1) fakeWidth: Int,
        @IntForgery(min = 1) fakeHeight: Int
    ) {
        // Given
        val testedCheck = DefaultCompositionPipelineFactory.textDetectorSizeCheck(null, mockSdkCore.internalLogger)

        // When / Then
        assertThat(testedCheck(fakeWidth, fakeHeight)).isTrue()
    }

    @Test
    fun `M refuse the size and log W textDetectorSizeCheck() {the detector throws}`(
        @IntForgery(min = 1) fakeWidth: Int,
        @IntForgery(min = 1) fakeHeight: Int
    ) {
        // Given
        whenever(mockTextDetector.canDetect(fakeWidth, fakeHeight)) doThrow IllegalStateException()
        val testedCheck = DefaultCompositionPipelineFactory.textDetectorSizeCheck(
            mockTextDetector,
            mockSdkCore.internalLogger
        )

        // When
        val result = testedCheck(fakeWidth, fakeHeight)

        // Then
        assertThat(result).isFalse()
        mockSdkCore.internalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            DefaultCompositionPipelineFactory.TEXT_DETECTOR_SIZE_CHECK_FAILED_MESSAGE,
            throwableClass = IllegalStateException::class.java,
            onlyOnce = true
        )
    }

    @Test
    fun `M detect what a custom detector detects W optionSelectorDetector()`() {
        // Given
        val stubViewGroup: ViewGroup = mock()
        val stubCustomDetector: OptionSelectorDetector = mock {
            on { isOptionSelector(stubViewGroup) } doReturn true
        }
        val testedDetector = DefaultCompositionPipelineFactory.optionSelectorDetector(listOf(stubCustomDetector))

        // When / Then
        assertThat(testedDetector.isOptionSelector(stubViewGroup)).isTrue()
    }

    @Test
    fun `M detect a spinner W optionSelectorDetector() { custom detectors refuse it }`() {
        // Given
        val stubSpinner: AppCompatSpinner = mock()
        val stubCustomDetector: OptionSelectorDetector = mock()
        val testedDetector = DefaultCompositionPipelineFactory.optionSelectorDetector(listOf(stubCustomDetector))

        // When / Then
        assertThat(testedDetector.isOptionSelector(stubSpinner)).isTrue()
    }

    private fun DefaultCompositionPipelineFactory.createPipeline() = create(
        mock<ResourceDataStoreManager>(),
        mock<ResourcesWriter>(),
        mock<RecordWriter>(),
        mock<RumContextProvider>(),
        mockApplication,
        mock<EmbeddedContentSlotRegistry>()
    )

    @Test
    fun `M resolve the input mapper W resolve() { built-in mappers, EditText subclass }`(
        forge: Forge
    ) {
        // Given
        val fakeEditTextClass = forge.anElementFrom(EditText::class.java, AutoCompleteTextView::class.java)
        val stubEditText = Mockito.mock(fakeEditTextClass)
        val testedRegistry = DefaultCompositionPipelineFactory.builtInCapturedMappers(
            mockSdkCore.internalLogger,
            emptyList(),
            canMaskText = false
        )

        // When
        val mapper = testedRegistry.resolve(stubEditText)

        // Then
        assertThat(mapper).isInstanceOf(CapturedEditTextMapper::class.java)
    }

    @Test
    fun `M not draw the view W capture() { built-in mappers, no text detector }`() {
        // Given
        val stubView = eligibleView()
        val fakeContext = pixelContext()
        val testedRegistry = DefaultCompositionPipelineFactory.builtInCapturedMappers(
            mockSdkCore.internalLogger,
            emptyList(),
            canMaskText = false
        )

        // When
        val result = testedRegistry.resolve(stubView).capture(stubView, fakeContext).map(fakeContext)
            as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verify(stubView, never()).draw(any())
    }

    @Test
    fun `M draw the view W capture() { built-in mappers, text detector }`() {
        // Given
        val stubView = eligibleView()
        val fakeContext = pixelContext()
        val testedRegistry = DefaultCompositionPipelineFactory.builtInCapturedMappers(
            mockSdkCore.internalLogger,
            emptyList(),
            canMaskText = true
        )

        // When
        testedRegistry.resolve(stubView).capture(stubView, fakeContext)

        // Then
        verify(stubView).draw(any())
    }

    // A custom view stands for one drawing in onDraw(), unlike a bare View that has nothing to draw.
    private fun eligibleView(): View {
        val stubView: View = mock<CustomDrawnView>()
        val stubResources: Resources = mock()
        val fakeMetrics = DisplayMetrics().apply {
            widthPixels = 1000
            heightPixels = 1000
        }
        whenever(stubResources.displayMetrics).thenReturn(fakeMetrics)
        whenever(stubView.resources).thenReturn(stubResources)
        whenever(stubView.width).thenReturn(100)
        whenever(stubView.height).thenReturn(50)
        whenever(stubView.getGlobalVisibleRect(any())).thenAnswer {
            it.getArgument<Rect>(0).set(0, 0, 100, 50)
            true
        }
        return stubView
    }

    private fun pixelContext(): CapturedMappingContext {
        val fakeFactory = DefaultCapturedIdentityFactory(RumViewIdentityScope("scope"))
        return CapturedMappingContext(
            fakeFactory,
            fakeFactory.view(fakeFactory.window("window"), "owner"),
            1f,
            bounds = CapturedBounds(0, 0, 100, 50),
            imagePrivacy = ImagePrivacy.MASK_NONE
        )
    }

    @Test
    fun `M give the producer the shared window source and RUM context provider W create`() {
        // Given
        val fakeWindowSources = mutableListOf<ActiveWindowSource>()
        val fakeRumContextProviders = mutableListOf<RumContextProvider>()
        val mockRumContextProvider = mock<RumContextProvider>()
        val testedFactory = createFactory(
            dynamicOptimizationEnabled = false,
            snapshotProducerFactory = { windowSource, rumContextProvider ->
                fakeWindowSources += windowSource
                fakeRumContextProviders += rumContextProvider
                NoOpCapturedSnapshotProducer()
            }
        )

        // When
        testedFactory.create(
            mock<ResourceDataStoreManager>(),
            mock<ResourcesWriter>(),
            mock<RecordWriter>(),
            mockRumContextProvider,
            mockApplication,
            mock<EmbeddedContentSlotRegistry>()
        )

        // Then
        assertThat(fakeWindowSources).hasSize(1)
        assertThat(fakeRumContextProviders).containsExactly(mockRumContextProvider)
    }

    @Test
    fun `M not create a recording time bank W create { dynamic optimization disabled }`() {
        // Given
        var fakeTimeBankConstructions = 0
        val testedFactory = createFactory(
            dynamicOptimizationEnabled = false,
            recordingTimeBankFactory = {
                fakeTimeBankConstructions++
                mock<TimeBank>()
            }
        )

        // When
        testedFactory.create(
            mock<ResourceDataStoreManager>(),
            mock<ResourcesWriter>(),
            mock<RecordWriter>(),
            mock<RumContextProvider>(),
            mockApplication,
            mock<EmbeddedContentSlotRegistry>()
        )

        // Then
        assertThat(fakeTimeBankConstructions).isZero()
    }

    @Test
    fun `M create a recording time bank W create { dynamic optimization enabled }`() {
        // Given
        var fakeTimeBankConstructions = 0
        val testedFactory = createFactory(
            dynamicOptimizationEnabled = true,
            recordingTimeBankFactory = {
                fakeTimeBankConstructions++
                mock<TimeBank>()
            }
        )

        // When
        testedFactory.create(
            mock<ResourceDataStoreManager>(),
            mock<ResourcesWriter>(),
            mock<RecordWriter>(),
            mock<RumContextProvider>(),
            mockApplication,
            mock<EmbeddedContentSlotRegistry>()
        )

        // Then
        assertThat(fakeTimeBankConstructions).isEqualTo(1)
    }

    @Test
    fun `M read the current activity W create`() {
        // Given
        whenever(mockInternalCallback.getCurrentActivity()).thenReturn(mock<Activity>())
        val testedFactory = createFactory(dynamicOptimizationEnabled = false)

        // When
        testedFactory.create(
            mock<ResourceDataStoreManager>(),
            mock<ResourcesWriter>(),
            mock<RecordWriter>(),
            mock<RumContextProvider>(),
            mockApplication,
            mock<EmbeddedContentSlotRegistry>()
        )

        // Then
        verify(mockInternalCallback).getCurrentActivity()
    }

    @Test
    fun `M capture nothing W capture() { the placeholder producer runs }`(forge: Forge) {
        // Given
        val fakeGeneration = CaptureGenerationContext(
            id = forge.aLong(min = 1L, max = 1_000L),
            startedAtNs = 0L,
            deadlineNs = Long.MAX_VALUE,
            timeProvider = { 0L }
        )

        // When
        val result = NoOpCapturedSnapshotProducer().capture(fakeGeneration)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M wait for quiet-screen admission and recover W resumeRecorders() { settled and deferred captures }`(
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        @StringForgery fakeViewId: String,
        @StringForgery fakeResourceId: String,
        @Mock mockFirstBitmap: Bitmap,
        @Mock mockSecondBitmap: Bitmap,
        @Mock mockIdentityFactory: CapturedIdentityFactory,
        @Mock mockExpiryExecutor: ScheduledExecutorService,
        @Mock mockRecordWriter: RecordWriter,
        @Mock mockRumContextProvider: RumContextProvider
    ) {
        // Given
        var fakeNowNs = 0L
        val scheduledTasks = mutableListOf<ClockTask>()
        val writtenRecords = mutableListOf<EnrichedRecord>()
        whenever(mockSdkCore.timeProvider.getDeviceElapsedTimeNanos()).thenAnswer { fakeNowNs }
        whenever(mockSdkCore.createScheduledExecutorService("sr-composition-expiry")).thenReturn(mockExpiryExecutor)
        doAnswer { invocation ->
            val task = ClockTask(
                dueAtNs = fakeNowNs + invocation.getArgument<TimeUnit>(2).toNanos(invocation.getArgument<Long>(1)),
                runnable = invocation.getArgument(0)
            )
            scheduledTasks += task
            task.future
        }.whenever(mockExpiryExecutor).schedule(any<Runnable>(), any(), any())
        whenever(mockRumContextProvider.getRumContext()).thenReturn(
            SessionReplayRumContext(fakeApplicationId, fakeSessionId, fakeViewId)
        )
        doAnswer { invocation ->
            writtenRecords += invocation.getArgument<EnrichedRecord>(0)
            null
        }.whenever(mockRecordWriter).write(any(), any())
        whenever(mockFirstBitmap.width).thenReturn(100)
        whenever(mockFirstBitmap.height).thenReturn(100)
        whenever(mockFirstBitmap.config).thenReturn(Bitmap.Config.ARGB_8888)
        whenever(mockSecondBitmap.width).thenReturn(100)
        whenever(mockSecondBitmap.height).thenReturn(100)
        whenever(mockSecondBitmap.config).thenReturn(Bitmap.Config.ARGB_8888)
        doAnswer { invocation ->
            invocation.getArgument<IntArray>(0).fill(0x11223344)
            null
        }.whenever(mockSecondBitmap).getPixels(any(), any(), any(), any(), any(), any(), any())
        whenever(mockBoundTextDetector.canDetect(100, 100)).thenReturn(true)
        doAnswer { invocation ->
            invocation.getArgument<(TextDetectionOutcome) -> Unit>(1).invoke(TextDetectionOutcome.Detected(emptyList()))
            null
        }.whenever(mockBoundTextDetector).detectTextRegions(any(), any())
        val fakeSnapshot = pixelFallbackSnapshot(fakeViewId, mockIdentityFactory, mockFirstBitmap, mockSecondBitmap)
        val fakeFixture = ConstructionIsolationFixture(
            fakeSnapshot = fakeSnapshot,
            textDetector = mockTextDetector,
            recordWriter = mockRecordWriter,
            rumContextProvider = mockRumContextProvider,
            onCaptureScheduled = { runnable, delayMs ->
                scheduledTasks += ClockTask(fakeNowNs + TimeUnit.MILLISECONDS.toNanos(delayMs), runnable)
            },
            onCaptureRemoved = { runnable ->
                scheduledTasks.filter { it.runnable === runnable }.forEach { it.cancelled = true }
            }
        )
        fun drainWork() {
            while (fakeFixture.fakeConstructionTasks.isNotEmpty() || fakeFixture.fakeCompletionTasks.isNotEmpty()) {
                while (fakeFixture.fakeConstructionTasks.isNotEmpty()) {
                    fakeFixture.fakeConstructionTasks.removeFirst().run()
                }
                while (fakeFixture.fakeCompletionTasks.isNotEmpty()) {
                    fakeFixture.fakeCompletionTasks.removeFirst().run()
                }
            }
        }
        fun advanceToMs(targetMs: Long) {
            val targetNs = TimeUnit.MILLISECONDS.toNanos(targetMs)
            while (true) {
                drainWork()
                val nextTask = scheduledTasks
                    .filter { !it.cancelled && !it.ran && it.dueAtNs <= targetNs }
                    .minByOrNull { it.dueAtNs }
                    ?: break
                fakeNowNs = maxOf(fakeNowNs, nextTask.dueAtNs)
                nextTask.ran = true
                nextTask.runnable.run()
            }
            fakeNowNs = maxOf(fakeNowNs, targetNs)
            drainWork()
        }

        // When / Then
        mockConstruction(ResourceResolver::class.java) { mockResolver, _ ->
            mockResolver.stub {
                on { resolveResourceIdFromBitmap(any(), any()) } doAnswer { invocation ->
                    invocation.getArgument<ResourceResolverCallback>(1).onSuccess(fakeResourceId)
                }
            }
        }.use {
            fakeFixture.withPipeline { testedPipeline ->
                testedPipeline.resumeRecorders()
                advanceToMs(64L)
                assertThat(writtenRecords).hasSize(1)
                val firstWireframes = writtenRecords.first().fullSnapshotWireframes()
                assertThat(firstWireframes.filterIsInstance<MobileSegment.Wireframe.ImageWireframe>()).hasSize(1)
                assertThat(firstWireframes.filterIsInstance<MobileSegment.Wireframe.PlaceholderWireframe>()).hasSize(1)

                advanceToMs(64L + 299L)
                assertThat(writtenRecords).hasSize(1)
                verify(mockBoundTextDetector, never()).detectTextRegions(any(), any())

                advanceToMs(64L + 300L)
                assertThat(writtenRecords).hasSize(1)

                advanceToMs(64L + 300L + 64L)
                assertThat(writtenRecords).hasSize(2)
                val secondWireframes = writtenRecords[1].fullSnapshotWireframes()
                assertThat(secondWireframes.filterIsInstance<MobileSegment.Wireframe.ImageWireframe>()).hasSize(2)
                assertThat(secondWireframes.filterIsInstance<MobileSegment.Wireframe.PlaceholderWireframe>()).isEmpty()
                verify(mockBoundTextDetector).detectTextRegions(eq(mockSecondBitmap), any())

                advanceToMs(64L + 300L + 64L + 10_000L)
                assertThat(writtenRecords).hasSize(2)
            }
        }
    }

    private fun EnrichedRecord.fullSnapshotWireframes(): List<MobileSegment.Wireframe> =
        records.filterIsInstance<MobileSegment.MobileRecord.MobileFullSnapshotRecord>().single().data.wireframes

    private fun pixelFallbackSnapshot(
        scope: String,
        identityFactory: CapturedIdentityFactory,
        firstBitmap: Bitmap,
        secondBitmap: Bitmap
    ): CapturedNativeSnapshot {
        val viewScope = RumViewIdentityScope(scope)
        val windowBounds = CapturedBounds(0, 0, 100, 100)
        val firstBounds = CapturedBounds(0, 0, 50, 100)
        val secondBounds = CapturedBounds(50, 0, 50, 100)
        val windowId = CapturedIdentity(viewScope, CapturedIdentityKind.WINDOW, null, emptyList(), "window", 0L)
        val firstOwner = CapturedIdentity(viewScope, CapturedIdentityKind.VIEW, null, listOf("window"), "owner-0", 1L)
        val secondOwner = CapturedIdentity(viewScope, CapturedIdentityKind.VIEW, null, listOf("window"), "owner-1", 2L)
        val firstImage = firstOwner.copy(
            kind = CapturedIdentityKind.WIREFRAME,
            wireframeKind = CapturedWireframeKind.IMAGE,
            wireId = 1_000L
        )
        val secondImage = secondOwner.copy(
            kind = CapturedIdentityKind.WIREFRAME,
            wireframeKind = CapturedWireframeKind.IMAGE,
            wireId = 1_001L
        )
        whenever(identityFactory.screenRoot()).thenReturn(
            CapturedIdentity(viewScope, CapturedIdentityKind.SCREEN_ROOT, null, emptyList(), "screen", 3_000L)
        )
        whenever(identityFactory.placeholderWireframe(firstOwner)).thenReturn(
            firstImage.copy(wireframeKind = CapturedWireframeKind.PLACEHOLDER, wireId = 2_000L)
        )
        whenever(identityFactory.placeholderWireframe(secondOwner)).thenReturn(
            secondImage.copy(wireframeKind = CapturedWireframeKind.PLACEHOLDER, wireId = 2_001L)
        )
        val window = CapturedNativeWindow(
            screenDensity = 1f,
            views = listOf(
                CapturedNativeView(
                    identity = windowId,
                    parentIndex = -1,
                    bounds = windowBounds,
                    alpha = 1.0,
                    viewData = CapturedViewData.Mapped(CapturedViewMapperResult.None),
                    clipToBounds = false,
                    explicitClip = null,
                    childPaddingClip = null
                ),
                CapturedNativeView(
                    identity = firstOwner,
                    parentIndex = 0,
                    bounds = firstBounds,
                    alpha = 1.0,
                    viewData = CapturedViewData.Mapped(
                        CapturedViewMapperResult.Wireframes(
                            CapturedWireframe.Pixel(firstImage, firstBounds, resource = PixelResource.Unresolved)
                        )
                    ),
                    clipToBounds = false,
                    explicitClip = null,
                    childPaddingClip = null
                ),
                CapturedNativeView(
                    identity = secondOwner,
                    parentIndex = 0,
                    bounds = secondBounds,
                    alpha = 1.0,
                    viewData = CapturedViewData.Mapped(
                        CapturedViewMapperResult.Wireframes(
                            CapturedWireframe.Pixel(secondImage, secondBounds, resource = PixelResource.Unresolved)
                        )
                    ),
                    clipToBounds = false,
                    explicitClip = null,
                    childPaddingClip = null
                )
            )
        )
        return CapturedNativeSnapshot(
            timestamp = 1L,
            scope = viewScope,
            windows = listOf(window),
            viewportSize = CapturedViewportSize(100L, 100L),
            pendingPixelCaptures = listOf(
                PendingPixelCapture(firstImage, firstOwner, firstBitmap, skipsTextDetection = true),
                PendingPixelCapture(secondImage, secondOwner, secondBitmap)
            ),
            identityFactory = identityFactory
        )
    }

    private class ClockTask(
        val dueAtNs: Long,
        val runnable: Runnable
    ) {
        var cancelled: Boolean = false
        var ran: Boolean = false
        val future: ScheduledFuture<*> = object : ScheduledFuture<Unit> {
            override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                cancelled = true
                return true
            }

            override fun isCancelled(): Boolean = cancelled

            override fun isDone(): Boolean = ran || cancelled

            override fun get() = Unit

            override fun get(timeout: Long, unit: TimeUnit) = Unit

            override fun getDelay(unit: TimeUnit): Long = 0L

            override fun compareTo(other: Delayed): Int = 0
        }
    }

    private inner class ConstructionIsolationFixture(
        private val fakeSnapshot: CapturedNativeSnapshot,
        private val textDetector: TextDetector? = null,
        private val recordWriter: RecordWriter = mock(),
        private val rumContextProvider: RumContextProvider = mock(),
        private val onCaptureScheduled: ((Runnable, Long) -> Unit)? = null,
        private val onCaptureRemoved: ((Runnable) -> Unit)? = null
    ) {
        val fakeConstructionTasks = ArrayDeque<Runnable>()
        val fakeCompletionTasks = ArrayDeque<Runnable>()
        private val fakeCaptureTasks = ArrayDeque<Runnable>()
        private val mockConstructionExecutor: ExecutorService = mock()
        private val mockCompletionExecutor: ExecutorService = mock()
        private val mockMainLooper: Looper = mock()
        private val mockObserver: ViewTreeObserver = mock { on { isAlive } doReturn true }
        private val mockRoot: View = mock { on { viewTreeObserver } doReturn mockObserver }
        private val mockWindow: Window = mock { on { peekDecorView() } doReturn mockRoot }
        private val mockActivity: Activity = mock { on { window } doReturn mockWindow }

        init {
            whenever(mockSdkCore.createSingleThreadExecutorService("sr-composition-construction"))
                .thenReturn(mockConstructionExecutor)
            whenever(mockSdkCore.createSingleThreadExecutorService("sr-composition-processing"))
                .thenReturn(mockCompletionExecutor)
            doAnswer {
                fakeConstructionTasks.addLast(it.getArgument(0))
                null
            }
                .whenever(mockConstructionExecutor).execute(any())
            doAnswer {
                fakeCompletionTasks.addLast(it.getArgument(0))
                null
            }
                .whenever(mockCompletionExecutor).execute(any())
            val fakeMetrics = DisplayMetrics().apply { density = 1f }
            val mockResources: Resources = mock { on { displayMetrics } doReturn fakeMetrics }
            whenever(mockApplication.resources).thenReturn(mockResources)
            whenever(mockInternalCallback.getCurrentActivity()).thenReturn(mockActivity)
        }

        fun withPipeline(block: (Recorder) -> Unit) {
            val testedFactory = createFactory(
                dynamicOptimizationEnabled = false,
                textDetector = textDetector,
                snapshotProducerFactory = { _, _ -> CapturedSnapshotProducer { fakeSnapshot } }
            )
            mockStatic(Looper::class.java).use { fakeLooper ->
                fakeLooper.`when`<Looper> { Looper.getMainLooper() }.thenReturn(mockMainLooper)
                mockConstruction(Handler::class.java) { mockHandler, _ ->
                    mockHandler.stub {
                        on { looper } doReturn mockMainLooper
                        on { post(any()) } doAnswer { invocation ->
                            invocation.getArgument<Runnable>(0).run()
                            true
                        }
                        on { postDelayed(any<Runnable>(), any()) } doAnswer { invocation ->
                            val delayMs = invocation.getArgument<Long>(1)
                            if (delayMs < 1_000L) {
                                val runnable = invocation.getArgument<Runnable>(0)
                                onCaptureScheduled?.invoke(runnable, delayMs) ?: fakeCaptureTasks.addLast(runnable)
                            }
                            true
                        }
                        on { removeCallbacks(any<Runnable>()) } doAnswer { invocation ->
                            onCaptureRemoved?.invoke(invocation.getArgument(0))
                            Unit
                        }
                    }
                }.use { fakeHandlers ->
                    val testedPipeline = testedFactory.create(
                        mock<ResourceDataStoreManager>(),
                        mock<ResourcesWriter>(),
                        recordWriter,
                        rumContextProvider,
                        mockApplication,
                        mock<EmbeddedContentSlotRegistry>()
                    )
                    whenever(mockRoot.handler).thenReturn(fakeHandlers.constructed().first())
                    try {
                        block(testedPipeline)
                    } finally {
                        testedPipeline.stopRecorders()
                        testedPipeline.stopProcessingRecords()
                    }
                }
            }
        }

        fun queueFirstCompletion(testedPipeline: Recorder) {
            testedPipeline.resumeRecorders()
            runCapture()
            fakeConstructionTasks.removeFirst().run()
        }

        fun runCapture() = fakeCaptureTasks.removeFirst().run()

        fun drawListener(): ViewTreeObserver.OnDrawListener {
            val fakeDrawListener = argumentCaptor<ViewTreeObserver.OnDrawListener>()
            verify(mockObserver).addOnDrawListener(fakeDrawListener.capture())
            return fakeDrawListener.firstValue
        }
    }

    private fun createFactory(
        dynamicOptimizationEnabled: Boolean,
        textDetector: TextDetector? = null,
        snapshotProducerFactory: (ActiveWindowSource, RumContextProvider) -> CapturedSnapshotProducer = { _, _ ->
            NoOpCapturedSnapshotProducer()
        },
        recordingTimeBankFactory: () -> TimeBank = { mock() }
    ) = DefaultCompositionPipelineFactory(
        sdkCore = mockSdkCore,
        internalCallback = mockInternalCallback,
        touchPrivacyManager = mock<TouchPrivacyManager>(),
        imagePrivacy = ImagePrivacy.MASK_ALL,
        textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
        textDetector = textDetector,
        dynamicOptimizationEnabled = dynamicOptimizationEnabled,
        snapshotProducerFactory = snapshotProducerFactory,
        recordingTimeBankFactory = recordingTimeBankFactory
    )
}

private open class CustomDrawnView(context: Context) : View(context)
