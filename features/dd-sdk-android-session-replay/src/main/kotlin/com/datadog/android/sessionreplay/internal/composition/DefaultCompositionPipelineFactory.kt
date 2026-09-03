/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.app.Application
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.internal.heatmaps.HeatmapIdentifierRegistry
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.SessionReplayInternalCallback
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.internal.TouchPrivacyManager
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedBackgroundShapeStyleResolver
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedEditTextMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedEmbeddedContentMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMapperTypeWrapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedPixelFallbackMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedTextViewMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewGroupFallbackMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapperRegistry
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedWebViewMapper
import com.datadog.android.sessionreplay.internal.embedded.EmbeddedContentSlotRegistry
import com.datadog.android.sessionreplay.internal.recorder.ComposedOptionSelectorDetector
import com.datadog.android.sessionreplay.internal.recorder.DefaultOptionSelectorDetector
import com.datadog.android.sessionreplay.internal.recorder.HeatmapIdentifierResolver
import com.datadog.android.sessionreplay.internal.recorder.Recorder
import com.datadog.android.sessionreplay.internal.recorder.RecordingTimeBank
import com.datadog.android.sessionreplay.internal.recorder.TimeBank
import com.datadog.android.sessionreplay.internal.resources.ResourceDataStoreManager
import com.datadog.android.sessionreplay.internal.storage.RecordWriter
import com.datadog.android.sessionreplay.internal.storage.ResourcesWriter
import com.datadog.android.sessionreplay.internal.utils.RumContextProvider
import com.datadog.android.sessionreplay.recorder.OptionSelectorDetector
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.sessionreplay.utils.DrawableToColorMapper
import java.util.concurrent.ScheduledExecutorService

/**
 * Wires every collaborator scoped to one composition recording session: the orchestrator and its
 * schedulers, the completion queue and its executor, and the draw-signal and touch interception.
 */
@Suppress("LongParameterList")
internal class DefaultCompositionPipelineFactory(
    private val sdkCore: FeatureSdkCore,
    private val internalCallback: SessionReplayInternalCallback,
    private val touchPrivacyManager: TouchPrivacyManager,
    private val imagePrivacy: ImagePrivacy,
    private val textAndInputPrivacy: TextAndInputPrivacy,
    private val compositionHostDecomposer: CompositionHostDecomposer? = null,
    private val textDetector: TextDetector? = null,
    private val dynamicOptimizationEnabled: Boolean,
    private val customDrawableMappers: List<DrawableToColorMapper> = emptyList(),
    private val customOptionSelectorDetectors: List<OptionSelectorDetector> = emptyList(),
    private val snapshotProducerFactory: ((ActiveWindowSource, RumContextProvider) -> CapturedSnapshotProducer)? = null,
    private val recordingTimeBankFactory: () -> TimeBank = { RecordingTimeBank() }
) : CompositionPipelineFactory {

    @Suppress("LongMethod")
    override fun create(
        resourceDataStoreManager: ResourceDataStoreManager,
        resourceWriter: ResourcesWriter,
        recordWriter: RecordWriter,
        rumContextProvider: RumContextProvider,
        application: Application,
        embeddedContentSlotRegistry: EmbeddedContentSlotRegistry,
        heatmapIdentifierRegistry: HeatmapIdentifierRegistry?
    ): Recorder {
        val internalLogger = sdkCore.internalLogger
        val windowSource = createWindowSource(internalLogger)
        val heatmapResolver = heatmapIdentifierRegistry?.let {
            HeatmapIdentifierResolver(application.packageName, it, internalLogger)
        }
        val skippedFrameNotifier = CaptureSkippedFrameNotifier(sdkCore)
        // Construction has a capture deadline and must not queue behind completion mapping or writes.
        val constructionExecutor = sdkCore.createSingleThreadExecutorService(CONSTRUCTION_EXECUTOR_NAME)
        val completionExecutor = sdkCore.createSingleThreadExecutorService(COMPLETION_EXECUTOR_NAME)
        val resourceResolverBundle = buildResourceResolver(
            appContext = application,
            sdkCore = sdkCore,
            resourceDataStoreManager = resourceDataStoreManager,
            resourcesWriter = resourceWriter,
            recordWriter = recordWriter,
            rumContextProvider = rumContextProvider,
            embeddedContentSlotRegistry = embeddedContentSlotRegistry,
            timeProvider = sdkCore.timeProvider,
            eventProcessingExecutorName = "sr-composition-event-processing"
        )
        val completionQueue = SnapshotCompletionQueue(
            executorService = completionExecutor,
            processor = DefaultSnapshotCompletionProcessor(
                rumContextProvider = rumContextProvider,
                recordWriter = recordWriter,
                internalLogger = internalLogger,
                timeProvider = sdkCore.timeProvider,
                resourceDataQueueHandler = resourceResolverBundle.dataQueueHandler,
                embeddedContentSlotRegistry = embeddedContentSlotRegistry
            ),
            internalLogger = internalLogger
        )
        // The generation expiry and the text detection timeouts are both short one-shot tasks.
        val expiryScheduler = ExecutorCaptureTaskScheduler(
            executorService = sdkCore.createScheduledExecutorService(EXPIRY_EXECUTOR_NAME),
            internalLogger = internalLogger
        )
        // Inference must not delay expiry tasks. This pipeline owns the detector's executor.
        val (boundTextDetector, textDetectionExecutor) = textDetector?.let { configuredDetector ->
            val executor = sdkCore.createScheduledExecutorService(TEXT_DETECTION_EXECUTOR_NAME)
            bindTextDetector(configuredDetector, executor, internalLogger, application)?.let { boundDetector ->
                boundDetector to executor
            }
        } ?: (null to null)
        val captureTimeProvider = CaptureTimeProvider { sdkCore.timeProvider.getDeviceElapsedTimeNanos() }
        lateinit var orchestrator: SnapshotCaptureOrchestrator
        val recaptureTrigger = RecaptureTrigger { orchestrator.requestCapture() }
        orchestrator = SnapshotCaptureOrchestrator(
            producer = snapshotProducerFactory?.invoke(windowSource, rumContextProvider)
                ?: defaultSnapshotProducer(
                    windowSource,
                    rumContextProvider,
                    heatmapResolver,
                    embeddedContentSlotRegistry
                ),
            processor = ChainedCapturedSnapshotProcessor(
                ExecutorCapturedSnapshotProcessor(constructionExecutor, internalLogger),
                PixelFallbackSnapshotProcessor(
                    resourceResolver = resourceResolverBundle.resourceResolver,
                    textDetector = boundTextDetector,
                    internalLogger = internalLogger,
                    detectionTimeoutScheduler = expiryScheduler,
                    recaptureTrigger = recaptureTrigger,
                    inFlightDetections = InFlightDetections(captureTimeProvider, expiryScheduler),
                    detectionAdmission = DetectionAdmission(expiryScheduler, recaptureTrigger)
                )
            ),
            consumer = completionQueue,
            timeProvider = captureTimeProvider,
            captureScheduler = HandlerCaptureTaskScheduler(),
            mainThreadExecutor = HandlerCaptureMainThreadExecutor(),
            expiryScheduler = expiryScheduler,
            timeBudget = createTimeBudget(),
            onFrameSkipped = { skippedFrameNotifier.notifySkippedFrame() },
            internalLogger = internalLogger
        )
        val interceptor = CompositionViewOnDrawInterceptor(
            windowSource = windowSource,
            onWindowsChanged = { orchestrator.requestCapture() },
            internalLogger = internalLogger
        )
        val touchInterceptor = CompositionWindowTouchInterceptor(
            appContext = application,
            recordWriter = recordWriter,
            timeProvider = sdkCore.timeProvider,
            rumContextProvider = rumContextProvider,
            touchPrivacyManager = touchPrivacyManager,
            internalLogger = internalLogger,
            windowSource = windowSource
        )
        return CompositionCapturePipeline(
            orchestrator = orchestrator,
            lifecycle = AndroidSnapshotCaptureLifecycle(
                application = application,
                interceptor = interceptor,
                touchInterceptor = touchInterceptor,
                internalLogger = internalLogger,
                currentActivity = internalCallback.getCurrentActivity()
            ),
            completionQueue = completionQueue,
            constructionExecutor = constructionExecutor,
            internalLogger = internalLogger,
            resourceResolver = resourceResolverBundle.resourceResolver,
            resourceDataQueueHandler = resourceResolverBundle.dataQueueHandler,
            textDetector = boundTextDetector,
            textDetectionExecutor = textDetectionExecutor
        )
    }

    // Binding crosses the optional SDK artifact boundary; incompatible implementations fail closed.
    private fun bindTextDetector(
        detector: TextDetector,
        executor: ScheduledExecutorService,
        internalLogger: InternalLogger,
        application: Application
    ): TextDetector? = try {
        detector.withExecutor(executor, internalLogger, sdkCore.timeProvider, application.assets)
    } catch (e: LinkageError) {
        executor.shutdown()
        logBindFailure(internalLogger, e)
        null
    }

    private fun logBindFailure(internalLogger: InternalLogger, error: Throwable) {
        internalLogger.log(
            level = InternalLogger.Level.WARN,
            target = InternalLogger.Target.MAINTAINER,
            messageBuilder = { TEXT_DETECTOR_BIND_FAILED_MESSAGE },
            throwable = error,
            onlyOnce = true
        )
    }

    private fun createWindowSource(internalLogger: InternalLogger): ActiveWindowSource {
        val hostCapture = compositionHostDecomposer?.let {
            CompositionHostCapture(it, internalLogger)
        }
        val touchPrivacyReader = WindowTouchPrivacyReader(
            internalLogger = internalLogger,
            readCompositionTouchPrivacy = hostCapture?.let { capture ->
                { view, shouldContinue ->
                    @Suppress("ThreadSafety") // WindowTouchPrivacyReader invokes this during its UI-thread pass.
                    capture.readTouchOverrideAreas(view, shouldContinue)
                }
            }
        )
        return ActiveWindowSource(
            refreshTouchPrivacyAfterCapture = compositionHostDecomposer != null,
            readTouchPrivacy = { view ->
                @Suppress("ThreadSafety") // ActiveWindowSource refreshes touch privacy only on the UI thread.
                touchPrivacyReader.read(view)
            }
        )
    }

    private fun defaultSnapshotProducer(
        windowSource: ActiveWindowSource,
        rumContextProvider: RumContextProvider,
        heatmapResolver: HeatmapIdentifierResolver?,
        embeddedContentSlotRegistry: EmbeddedContentSlotRegistry
    ): CapturedSnapshotProducer {
        val canDetectSize = textDetectorSizeCheck(textDetector, sdkCore.internalLogger)
        val embeddedContentMapper = CapturedEmbeddedContentMapper(
            embeddedContentSlotRegistry,
            internalLogger = sdkCore.internalLogger
        )
        return AndroidCapturedSnapshotProducer(
            windowSource = windowSource,
            scopeProvider = DefaultRumViewScopeProvider(rumContextProvider),
            timeProvider = sdkCore.timeProvider,
            traversal = AndroidWindowTraversal(
                mapperRegistry = builtInCapturedMappers(
                    sdkCore.internalLogger,
                    customDrawableMappers,
                    canMaskText = textDetector != null,
                    canDetectSize = canDetectSize
                ),
                internalLogger = sdkCore.internalLogger,
                compositionHostDecomposer = compositionHostDecomposer,
                textAndInputPrivacy = textAndInputPrivacy,
                rootImagePrivacy = imagePrivacy,
                pixelCapture = ViewPixelCapture(
                    sdkCore.internalLogger,
                    canMaskText = textDetector != null,
                    canDetectSize = canDetectSize
                ),
                optionSelectorDetector = optionSelectorDetector(customOptionSelectorDetectors),
                heatmapResolver = heatmapResolver,
                embeddedContentMapper = embeddedContentMapper
            ),
            touchPrivacyManager = touchPrivacyManager,
            embeddedContentMapper = embeddedContentMapper
        )
    }

    private fun createTimeBudget(): CaptureTimeBudget = if (dynamicOptimizationEnabled) {
        TimeBankCaptureTimeBudget(recordingTimeBankFactory())
    } else {
        CaptureTimeBudget.UNLIMITED
    }

    internal companion object {
        private const val CONSTRUCTION_EXECUTOR_NAME = "sr-composition-construction"
        private const val COMPLETION_EXECUTOR_NAME = "sr-composition-processing"
        private const val EXPIRY_EXECUTOR_NAME = "sr-composition-expiry"
        private const val TEXT_DETECTION_EXECUTOR_NAME = "sr-text-detection"
        internal const val TEXT_DETECTOR_BIND_FAILED_MESSAGE =
            "Giving the text detector its executor failed, so captures that need it fall back to a placeholder"
        internal const val TEXT_DETECTOR_SIZE_CHECK_FAILED_MESSAGE =
            "Asking the text detector whether it can take a capture failed, so the capture falls back to a placeholder"

        // Asked on the main thread before a capture that needs detection is drawn. The detector is optional
        // third-party code, so a check that fails counts as a refusal: the capture falls back without being drawn.
        @Suppress("TooGenericExceptionCaught")
        internal fun textDetectorSizeCheck(
            detector: TextDetector?,
            internalLogger: InternalLogger
        ): (widthPx: Int, heightPx: Int) -> Boolean = { widthPx, heightPx ->
            try {
                detector?.canDetect(widthPx, heightPx) ?: true
            } catch (e: Exception) {
                logSizeCheckFailure(internalLogger, e)
            } catch (e: LinkageError) {
                logSizeCheckFailure(internalLogger, e)
            }
        }

        private fun logSizeCheckFailure(internalLogger: InternalLogger, error: Throwable): Boolean {
            internalLogger.log(
                level = InternalLogger.Level.WARN,
                target = InternalLogger.Target.MAINTAINER,
                messageBuilder = { TEXT_DETECTOR_SIZE_CHECK_FAILED_MESSAGE },
                throwable = error,
                onlyOnce = true
            )
            return false
        }

        // Custom detectors come first, as in the legacy recorder.
        internal fun optionSelectorDetector(customDetectors: List<OptionSelectorDetector>): OptionSelectorDetector =
            ComposedOptionSelectorDetector(customDetectors + DefaultOptionSelectorDetector())

        // Typed mappers resolve in order: EditText must precede its TextView superclass to mask inputs.
        internal fun builtInCapturedMappers(
            internalLogger: InternalLogger,
            customDrawableMappers: List<DrawableToColorMapper>,
            canMaskText: Boolean,
            canDetectSize: (widthPx: Int, heightPx: Int) -> Boolean = { _, _ -> true }
        ): CapturedViewMapperRegistry {
            val backgroundResolver = CapturedBackgroundShapeStyleResolver(
                internalLogger = internalLogger,
                drawableToColorMapper = DrawableToColorMapper.getDefault(customDrawableMappers)
            )
            return CapturedViewMapperRegistry(
                mappers = listOf(
                    CapturedMapperTypeWrapper(WebView::class.java, CapturedWebViewMapper()),
                    CapturedMapperTypeWrapper(
                        EditText::class.java,
                        CapturedEditTextMapper(
                            backgroundShapeStyleResolver = backgroundResolver,
                            internalLogger = internalLogger,
                            canMaskText = canMaskText,
                            canDetectSize = canDetectSize
                        )
                    ),
                    CapturedMapperTypeWrapper(
                        TextView::class.java,
                        CapturedTextViewMapper<TextView>(
                            backgroundShapeStyleResolver = backgroundResolver,
                            internalLogger = internalLogger,
                            canMaskText = canMaskText,
                            canDetectSize = canDetectSize
                        )
                    )
                ),
                fallbackMapper = CapturedPixelFallbackMapper(
                    fallbackMapper = CapturedViewGroupFallbackMapper(
                        backgroundShapeStyleResolver = backgroundResolver
                    ),
                    internalLogger = internalLogger,
                    canMaskText = canMaskText,
                    canDetectSize = canDetectSize
                ),
                internalLogger = internalLogger
            )
        }
    }
}
