/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import android.content.Context
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureContextUpdateReceiver
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.net.RequestFactory
import com.datadog.android.api.storage.FeatureStorageConfiguration
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.internal.aggregation.EvaluationAggregator
import com.datadog.android.flags.internal.aggregation.EvaluationTargetingKey
import com.datadog.android.flags.internal.net.EvaluationsRequestFactory
import com.datadog.android.flags.internal.storage.EvaluationEventRecordWriter
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.internal.data.DataClearable
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.rumContext
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.privacy.TrackingConsentProviderCallback
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Flags Evaluations sub-feature class, registered by FlagsFeature.
 *
 * This feature handles aggregation and storage of flag evaluation events,
 * separate from exposure logging. Events are uploaded to /api/v2/flagevaluation.
 *
 * It drops the evaluations made under [TrackingConsent.NOT_GRANTED]. A flush writes the aggregate with the consent
 * of the flush, so an evaluation kept until a change to [TrackingConsent.GRANTED] would be uploaded. It reads the
 * consent from the SDK context, without blocking, and then follows its changes. A change from
 * [TrackingConsent.NOT_GRANTED] drops the aggregate, which can hold evaluations made before the first read. Like
 * the SDK keeps the events of [TrackingConsent.PENDING], it keeps the evaluations made under it.
 */
internal class EvaluationsFeature(
    private val sdkCore: FeatureSdkCore,
    internal val flagsConfiguration: FlagsConfiguration
) : StorageBackedFeature,
    FeatureContextUpdateReceiver,
    TrackingConsentProviderCallback,
    DataClearable {

    internal val initialized = AtomicBoolean(false)

    /**
     * The evaluation events processor for aggregating flag evaluations.
     * Created during initialization and stopped during shutdown.
     */
    @Volatile
    private var evaluationProcessor: EvaluationEventsProcessor? = null

    private var scheduledExecutor: ScheduledExecutorService? = null

    /**
     * Cached context for evaluation events.
     * Updated when RUM context changes via [onContextUpdate].
     */
    @Volatile
    private var rumContext: RumContext? = null

    // Null until the first context read or consent change reports it. A change can arrive before that read
    // completes, so the read sets the consent only while it is still null.
    private val trackingConsent = AtomicReference<TrackingConsent?>(null)

    // region Feature

    override val name: String = Feature.FLAGS_EVALUATIONS_FEATURE_NAME
    override val storageConfiguration = FeatureStorageConfiguration.DEFAULT

    override val requestFactory: RequestFactory = EvaluationsRequestFactory(
        internalLogger = sdkCore.internalLogger,
        customEvaluationEndpoint = flagsConfiguration.customEvaluationEndpoint
    )

    override fun onInitialize(appContext: Context) {
        if (initialized.get()) {
            return
        }

        // Register for context updates (will trigger onContextUpdate immediately if RUM has context)
        sdkCore.setContextUpdateReceiver(this)

        // Create the evaluation processor
        val executor = sdkCore.createScheduledExecutorService(EXECUTOR_NAME)
        scheduledExecutor = executor

        val writer = EvaluationEventRecordWriter(sdkCore)
        val aggregator = EvaluationAggregator(DEFAULT_MAX_AGGREGATIONS)
        evaluationProcessor = EvaluationEventsProcessor(
            writer = writer,
            timeProvider = sdkCore.timeProvider,
            scheduledExecutor = executor,
            internalLogger = sdkCore.internalLogger,
            flushIntervalMs = flagsConfiguration.evaluationFlushIntervalMs,
            aggregator = aggregator
        )

        // The SDK core reports the later changes with onConsentUpdated.
        trackingConsent.set(null)
        sdkCore.getFeature(name)?.withContext { datadogContext ->
            trackingConsent.compareAndSet(null, datadogContext.trackingConsent)
        }

        initialized.set(true)
    }

    override fun onStop() {
        sdkCore.removeContextUpdateReceiver(this)

        evaluationProcessor?.stop()
        evaluationProcessor = null

        @Suppress("UnsafeThirdPartyFunctionCall") // shutdown() is safe - Android doesn't use SecurityManager
        scheduledExecutor?.shutdown()
        scheduledExecutor = null

        rumContext = null
        initialized.set(false)
    }

    // endregion

    // region FeatureContextUpdateReceiver

    override fun onContextUpdate(featureName: String, context: Map<String, Any?>) {
        if (featureName == Feature.RUM_FEATURE_NAME) {
            rumContext = context.rumContext()
        }
    }

    // endregion

    // region TrackingConsentProviderCallback

    override fun onConsentUpdated(previousConsent: TrackingConsent, newConsent: TrackingConsent) {
        trackingConsent.set(newConsent)
        if (previousConsent == TrackingConsent.NOT_GRANTED) evaluationProcessor?.discard()
    }

    // endregion

    // region DataClearable

    /** Drops the aggregate, so that a later flush cannot write the evaluations of the cleared data. */
    override fun clearAllData() {
        evaluationProcessor?.discard()
    }

    // endregion

    // region Evaluation Processing

    /**
     * Processes a flag evaluation event, adding the current DDContext.
     */
    internal fun processEvaluation(
        flagKey: String,
        context: EvaluationContext?,
        variantKey: String?,
        allocationKey: String?,
        errorCode: String?,
        errorMessage: String?,
        observeFullEvaluationData: Boolean = false,
        telemetryTargetingKey: String? = context?.targetingKey,
        preparedTargetingKey: EvaluationTargetingKey? = null,
        features: Map<String, Any> = emptyMap()
    ) {
        if (trackingConsent.get() == TrackingConsent.NOT_GRANTED) return
        val processor = evaluationProcessor ?: return
        val currentDdContext = rumContext

        processor.processEvaluation(
            flagKey = flagKey,
            context = context,
            rumApplicationId = currentDdContext?.applicationId,
            rumViewName = currentDdContext?.viewName,
            variantKey = variantKey,
            allocationKey = allocationKey,
            errorCode = errorCode,
            errorMessage = errorMessage,
            observeFullEvaluationData = observeFullEvaluationData,
            telemetryTargetingKey = telemetryTargetingKey,
            preparedTargetingKey = preparedTargetingKey,
            features = features
        )
    }

    /**
     * Like [processEvaluation], for an evaluation made at [evaluationTimestampMs], in milliseconds since the epoch.
     * The [errorCode] is also the error message.
     */
    internal fun processEvaluationAt(
        evaluationTimestampMs: Long,
        flagKey: String,
        context: EvaluationContext,
        variantKey: String?,
        allocationKey: String?,
        errorCode: String?,
        observeFullEvaluationData: Boolean,
        features: Map<String, Any>
    ) {
        if (trackingConsent.get() == TrackingConsent.NOT_GRANTED) return
        val processor = evaluationProcessor ?: return
        val currentDdContext = rumContext

        processor.processEvaluation(
            flagKey = flagKey,
            context = context,
            rumApplicationId = currentDdContext?.applicationId,
            rumViewName = currentDdContext?.viewName,
            variantKey = variantKey,
            allocationKey = allocationKey,
            errorCode = errorCode,
            errorMessage = errorCode,
            observeFullEvaluationData = observeFullEvaluationData,
            features = features,
            evaluationTimestampMs = evaluationTimestampMs
        )
    }

    // endregion

    internal companion object {
        internal const val DEFAULT_MAX_AGGREGATIONS = 1000
        private const val EXECUTOR_NAME = "flags-evaluation"
    }
}
