/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.internal.async.DataQueueHandler
import com.datadog.android.sessionreplay.internal.recorder.Recorder
import com.datadog.android.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolver
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import java.util.concurrent.ExecutorService

/**
 * Owns the composition capture lifecycle and its construction and completion workers. Once its
 * processing is stopped, it also releases the [textDetector] and then shuts down [textDetectionExecutor],
 * which only that detector runs on: the pipeline is not used again, and nothing else stops them.
 */
internal class CompositionCapturePipeline(
    private val orchestrator: SnapshotCaptureOrchestrator,
    private val lifecycle: CompositionCaptureLifecycle,
    private val completionQueue: SnapshotCompletionQueue,
    private val constructionExecutor: ExecutorService,
    private val internalLogger: InternalLogger,
    private val resourceResolver: ResourceResolver? = null,
    private val resourceDataQueueHandler: DataQueueHandler? = null,
    private val textDetector: TextDetector? = null,
    private val textDetectionExecutor: ExecutorService? = null,
    private val sourceImageResources: DefaultCompositionSourceImageResources? = null,
    private val textResources: DefaultCompositionTextResources? = null,
    private val compatibilityImages: DefaultImageWireframeHelper? = null
) : Recorder {
    override fun process(identifier: String, data: ByteArray, mimeType: String?) {
        resourceDataQueueHandler?.addResourceItemFromEmbeddedContent(identifier, data, mimeType)
        resourceDataQueueHandler?.tryToConsumeItems()
    }

    override fun registerCallbacks() {
        lifecycle.registerCallbacks()
        resourceResolver?.registerCallbacks()
    }

    override fun unregisterCallbacks() {
        lifecycle.unregisterCallbacks()
        resourceResolver?.unregisterCallbacks()
    }

    override fun stopProcessingRecords() {
        compatibilityImages?.stopImageSnapshots()
        resourceResolver?.stopImageWork(cancelQueued = true)
        sourceImageResources?.stop()
        textResources?.stop()
        orchestrator.shutdown()
        constructionExecutor.shutdownNow()
        completionQueue.stop()
        resourceDataQueueHandler?.clearAndStopProcessingQueue()
        releaseTextDetector()
        // After the release, so that the release task it queued still runs.
        textDetectionExecutor?.shutdown()
    }

    override fun resumeRecorders() {
        resourceResolver?.resumeImageWork()
        orchestrator.start()
        lifecycle.start()
    }

    override fun onRumViewChanged() {
        orchestrator.requestCapture()
    }

    /** A full generation includes current slot geometry, including slots in otherwise idle hosts. */
    override fun requestCapture(slotIds: Set<String>) {
        if (slotIds.isEmpty()) return
        orchestrator.requestCapture()
    }

    // Composition captures follow draw signals through the orchestrator's scheduler.
    override fun onViewTransition() = Unit

    override fun stopRecorders() {
        compatibilityImages?.stopImageSnapshots()
        resourceResolver?.stopImageWork()
        lifecycle.stop()
        orchestrator.stop()
    }

    // Only for the optional detector: its failure must not leave the shutdown unfinished.
    @Suppress("TooGenericExceptionCaught")
    private fun releaseTextDetector() {
        try {
            textDetector?.release()
        } catch (e: Exception) {
            logReleaseFailure(e)
        } catch (e: LinkageError) {
            logReleaseFailure(e)
        }
    }

    private fun logReleaseFailure(error: Throwable) {
        internalLogger.log(
            level = InternalLogger.Level.WARN,
            target = InternalLogger.Target.MAINTAINER,
            messageBuilder = { TEXT_DETECTOR_RELEASE_FAILED_MESSAGE },
            throwable = error,
            onlyOnce = true
        )
    }

    internal companion object {
        internal const val TEXT_DETECTOR_RELEASE_FAILED_MESSAGE =
            "Releasing the text detector failed; the detector is dropped"
    }
}
