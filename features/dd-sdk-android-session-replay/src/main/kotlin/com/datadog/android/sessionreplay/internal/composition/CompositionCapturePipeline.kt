/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.internal.async.DataQueueHandler
import com.datadog.android.sessionreplay.internal.recorder.Recorder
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
    private val textDetectionExecutor: ExecutorService? = null
) : Recorder {
    override fun registerCallbacks() {
        lifecycle.registerCallbacks()
        resourceResolver?.registerCallbacks()
    }

    override fun unregisterCallbacks() {
        lifecycle.unregisterCallbacks()
        resourceResolver?.unregisterCallbacks()
    }

    override fun stopProcessingRecords() {
        orchestrator.shutdown()
        constructionExecutor.shutdownNow()
        completionQueue.stop()
        resourceDataQueueHandler?.clearAndStopProcessingQueue()
        releaseTextDetector()
        // After the release, so that the task which closes the recognizer still runs.
        textDetectionExecutor?.shutdown()
    }

    override fun resumeRecorders() {
        orchestrator.start()
        lifecycle.start()
    }

    override fun onRumViewChanged() {
        orchestrator.requestCapture()
    }

    /** Embedded content is not captured by this pipeline yet, so the request is only reported. */
    override fun requestCapture(slotIds: Set<String>) {
        if (slotIds.isEmpty()) return
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            { EMBEDDED_CONTENT_UNSUPPORTED_WITH_COMPOSITION_RECORDING_MESSAGE },
            onlyOnce = true
        )
    }

    // Composition captures follow draw signals through the orchestrator's scheduler.
    override fun onViewTransition() = Unit

    override fun stopRecorders() {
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
        internal const val EMBEDDED_CONTENT_UNSUPPORTED_WITH_COMPOSITION_RECORDING_MESSAGE = "Embedded content is " +
            "not supported by the composition-tree recording pipeline yet. No embedded content will be recorded " +
            "for this session."
    }
}
