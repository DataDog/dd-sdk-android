/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview

import android.webkit.WebView
import androidx.annotation.FloatRange
import androidx.annotation.MainThread
import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.storage.NoOpDataWriter
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.lint.InternalApi
import com.datadog.android.webview.internal.DatadogEventBridge
import com.datadog.android.webview.internal.MixedWebViewEventConsumer
import com.datadog.android.webview.internal.NoOpWebViewEventConsumer
import com.datadog.android.webview.internal.WebViewEventConsumer
import com.datadog.android.webview.internal.log.WebViewLogEventConsumer
import com.datadog.android.webview.internal.log.WebViewLogsFeature
import com.datadog.android.webview.internal.profiling.WebViewProfilingEventConsumer
import com.datadog.android.webview.internal.profiling.WebViewProfilingEventMapper
import com.datadog.android.webview.internal.profiling.WebViewProfilingFeature
import com.datadog.android.webview.internal.profiling.WebViewProfilingRequestFactory
import com.datadog.android.webview.internal.replay.WebViewReplayEventConsumer
import com.datadog.android.webview.internal.replay.WebViewReplayEventMapper
import com.datadog.android.webview.internal.replay.WebViewReplayFeature
import com.datadog.android.webview.internal.rum.TimestampOffsetProvider
import com.datadog.android.webview.internal.rum.WebViewRumEventConsumer
import com.datadog.android.webview.internal.rum.WebViewRumEventContextProvider
import com.datadog.android.webview.internal.rum.WebViewRumEventMapper
import com.datadog.android.webview.internal.rum.WebViewRumFeature
import com.datadog.android.webview.internal.rum.domain.NoOpNativeRumViewsCache
import java.util.Locale

/**
 * An entry point to Datadog WebView Tracking feature.
 */
object WebViewTracking {

    /**
     * Attach the bridge to track events from the WebView as part of the same session.
     * This method must be called from the Main Thread.
     * Please note that:
     * - you need to enable the JavaScript support in the WebView settings for this feature
     * to be functional:
     * ```
     * webView.settings.javaScriptEnabled = true
     * ```
     * - by default, navigation will happen outside your application (in a browser or a different app). To prevent
     * that and ensure Datadog can track the full WebView user journey, attach a [android.webkit.WebViewClient] to your
     * WebView, as following:
     * ```
     * webView.webViewClient = WebViewClient()
     * ```
     * The WebView events will not be tracked unless the web page's URL Host is part of
     * the list of allowed hosts.
     *
     * Each entry may be a plain host name (e.g. `example.com`) or a wildcard pattern containing a
     * single `*`. A wildcard may only match subdomains of a registrable domain:
     * - accepted: `*.example.com`, `preview-*.example.com`, `*.example.co.uk`
     * - rejected: `*`, `*.com`, `*example.com` (too broad), `*-preview.example.com` (the `*` must end a label)
     *
     * Invalid entries are dropped and the reason is logged.
     *
     * @param webView the webView on which to attach the bridge.
     * @param allowedHosts a list of all the hosts (plain host names or wildcard patterns) that you want
     * to track when loaded in the WebView (e.g.: `listOf("example.com", "*.example.net", "preview-*.example.com")`).
     * @param logsSampleRate the sample rate for logs coming from the WebView, in percent. A value of `30` means we'll
     * send 30% of the logs. If value is `0`, no logs will be sent to Datadog. Default is 100.0 (ie: all logs are sent).
     * @param sdkCore SDK instance on which to attach the bridge.
     * [More here](https://developer.android.com/guide/webapps/webview#HandlingNavigation).
     */
    @MainThread
    @JvmOverloads
    @JvmStatic
    fun enable(
        webView: WebView,
        allowedHosts: List<String>,
        @FloatRange(from = 0.0, to = 100.0) logsSampleRate: Float = 100f,
        sdkCore: SdkCore = Datadog.getInstance()
    ) {
        val featureSdkCore = sdkCore as FeatureSdkCore
        if (!webView.settings.javaScriptEnabled) {
            featureSdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { JAVA_SCRIPT_NOT_ENABLED_WARNING_MESSAGE }
            )
        }
        // see Session Replay feature initialization regarding useContextThread=false
        val featureContext = featureSdkCore.getFeatureContext(
            Feature.SESSION_REPLAY_FEATURE_NAME,
            useContextThread = false
        )
        val privacyLevel = resolvePrivacy(featureContext)
        val webViewEventConsumer = buildWebViewEventConsumer(
            featureSdkCore,
            logsSampleRate,
            System.identityHashCode(webView).toString()
        )
        val webViewRumFeature = featureSdkCore
            .getFeature(Feature.WEB_RUM_FEATURE_NAME)
            ?.unwrap<StorageBackedFeature>() as? WebViewRumFeature
        webView.addJavascriptInterface(
            DatadogEventBridge(
                webViewEventConsumer,
                (featureSdkCore as InternalSdkCore).getPersistenceExecutorService(),
                allowedHosts,
                privacyLevel,
                webViewRumFeature,
                featureSdkCore,
                featureSdkCore.internalLogger
            ),
            DATADOG_EVENT_BRIDGE_NAME
        )
        featureSdkCore.internalLogger.logApiUsage {
            InternalTelemetryEvent.ApiUsage.TrackWebView()
        }
    }

    private fun resolvePrivacy(featureContext: Map<String, Any?>): String {
        val imagePrivacy = featureContext[SESSION_REPLAY_IMAGE_PRIVACY_KEY] as? String
            ?: SESSION_REPLAY_MASK_ALL_IMAGE_PRIVACY
        val touchPrivacy = featureContext[SESSION_REPLAY_TOUCH_PRIVACY_KEY] as? String
            ?: SESSION_REPLAY_MASK_ALL_TOUCH_PRIVACY
        val textAndInputPrivacy =
            featureContext[SESSION_REPLAY_TEXT_AND_INPUT_PRIVACY_KEY] as? String
                ?: SESSION_REPLAY_MASK_ALL_TEXT_PRIVACY

        return if (isMaskNone(imagePrivacy, touchPrivacy, textAndInputPrivacy)) {
            SESSION_REPLAY_MASK_NONE_PRIVACY
        } else if (isMaskInputs(imagePrivacy, touchPrivacy, textAndInputPrivacy)) {
            SESSION_REPLAY_MASK_INPUTS_PRIVACY
        } else {
            SESSION_REPLAY_MASK_ALL_PRIVACY
        }
    }

    private fun isMaskNone(imagePrivacy: String, touchPrivacy: String, textAndInputPrivacy: String): Boolean {
        return touchPrivacy.lowercase(Locale.US) == SESSION_REPLAY_MASK_NONE_TOUCH_PRIVACY &&
            imagePrivacy.lowercase(Locale.US) == SESSION_REPLAY_MASK_NONE_IMAGE_PRIVACY &&
            textAndInputPrivacy.lowercase(Locale.US) == SESSION_REPLAY_MASK_NONE_TEXT_PRIVACY
    }

    private fun isMaskInputs(imagePrivacy: String, touchPrivacy: String, textAndInputPrivacy: String): Boolean {
        return touchPrivacy.lowercase(Locale.US) == SESSION_REPLAY_MASK_NONE_TOUCH_PRIVACY &&
            imagePrivacy.lowercase(Locale.US) == SESSION_REPLAY_MASK_NONE_IMAGE_PRIVACY &&
            textAndInputPrivacy.lowercase(Locale.US) == SESSION_REPLAY_MASK_INPUTS_TEXT_PRIVACY
    }

    private fun buildWebViewEventConsumer(
        sdkCore: FeatureSdkCore,
        logsSampleRate: Float,
        webViewId: String?
    ): WebViewEventConsumer<String> {
        val webViewRumFeature = resolveRumFeature(sdkCore)
        val webViewLogsFeature = resolveLogsFeature(sdkCore)
        val webViewReplayFeature = resolveReplayFeature(sdkCore)
        val webViewProfilingFeature = resolveProfilingFeature(sdkCore)
        if (webViewLogsFeature == null && webViewRumFeature == null) {
            return NoOpWebViewEventConsumer()
        } else {
            // it is very important that the timestamp offset provider is shared between the
            // different consumers, otherwise we might end up with different offsets for the replay
            // and rum browser events for the same view id.
            val timestampOffsetProvider = TimestampOffsetProvider(sdkCore.internalLogger)
            val contextProvider = WebViewRumEventContextProvider(sdkCore.internalLogger)
            val nativeRumActivityHandler = webViewRumFeature?.nativeRumViewsCache ?: NoOpNativeRumViewsCache()
            return MixedWebViewEventConsumer(
                WebViewRumEventConsumer(
                    sdkCore = sdkCore,
                    offsetProvider = timestampOffsetProvider,
                    dataWriter = webViewRumFeature?.dataWriter ?: NoOpDataWriter(),
                    webViewRumEventMapper = WebViewRumEventMapper(nativeRumActivityHandler),
                    contextProvider = contextProvider
                ),
                webViewId?.let {
                    WebViewReplayEventConsumer(
                        sdkCore = sdkCore,
                        dataWriter = webViewReplayFeature?.dataWriter ?: NoOpDataWriter(),
                        contextProvider = contextProvider,
                        webViewReplayEventMapper = WebViewReplayEventMapper(
                            it,
                            timestampOffsetProvider
                        )
                    )
                } ?: NoOpWebViewEventConsumer(),
                WebViewLogEventConsumer(
                    sdkCore = sdkCore,
                    userLogsWriter = webViewLogsFeature?.dataWriter ?: NoOpDataWriter(),
                    rumContextProvider = contextProvider,
                    sampleRate = logsSampleRate
                ),
                WebViewProfilingEventConsumer(
                    sdkCore = sdkCore,
                    dataWriter = webViewProfilingFeature?.dataWriter ?: NoOpDataWriter(),
                    webViewProfilingEventMapper = WebViewProfilingEventMapper(sdkCore.internalLogger)
                ),
                sdkCore.internalLogger
            )
        }
    }

    private fun resolveRumFeature(sdkCore: FeatureSdkCore): WebViewRumFeature? {
        (
            sdkCore.getFeature(Feature.WEB_RUM_FEATURE_NAME)
                ?.unwrap<StorageBackedFeature>() as? WebViewRumFeature
            )?.let {
            return it
        }
        val rumFeature = sdkCore.getFeature(Feature.RUM_FEATURE_NAME)
            ?.unwrap<StorageBackedFeature>()
        return if (rumFeature != null) {
            WebViewRumFeature(sdkCore, rumFeature.requestFactory)
                .apply { sdkCore.registerFeature(this) }
        } else {
            sdkCore.internalLogger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                { RUM_FEATURE_MISSING_INFO }
            )
            null
        }
    }

    private fun resolveReplayFeature(sdkCore: FeatureSdkCore): WebViewReplayFeature? {
        (
            sdkCore.getFeature(Feature.WEB_SESSION_REPLAY_FEATURE_NAME)
                ?.unwrap<StorageBackedFeature>() as? WebViewReplayFeature
            )?.let {
            return it
        }
        val sessionReplayFeature = sdkCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME)
            ?.unwrap<StorageBackedFeature>()
        return if (sessionReplayFeature != null) {
            WebViewReplayFeature(sdkCore, sessionReplayFeature.requestFactory)
                .apply { sdkCore.registerFeature(this) }
        } else {
            sdkCore.internalLogger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                { SESSION_REPLAY_FEATURE_MISSING_INFO }
            )
            null
        }
    }

    // Register eagerly when native RUM is present (matching WebViewRumFeature, WebViewLogsFeature,
    // and WebViewReplayFeature) so persisted web_profiling batches from previous sessions are
    // recovered for upload on restart and included in Datadog.clearAllData(), and feature
    // initialization/teardown stays coordinated with the SDK lifecycle (Datadog.stopInstance())
    // rather than racing from a bridge worker thread.
    private fun resolveProfilingFeature(sdkCore: FeatureSdkCore): WebViewProfilingFeature? {
        (
            sdkCore.getFeature(Feature.WEB_PROFILING_FEATURE_NAME)
                ?.unwrap<StorageBackedFeature>() as? WebViewProfilingFeature
            )?.let {
            return it
        }
        return if (sdkCore.getFeature(Feature.RUM_FEATURE_NAME) != null) {
            WebViewProfilingFeature(
                WebViewProfilingRequestFactory(sdkCore.internalLogger)
            ).apply { sdkCore.registerFeature(this) }
        } else {
            null
        }
    }

    private fun resolveLogsFeature(sdkCore: FeatureSdkCore): WebViewLogsFeature? {
        (
            sdkCore.getFeature(Feature.WEB_LOGS_FEATURE_NAME)
                ?.unwrap<StorageBackedFeature>() as? WebViewLogsFeature
            )?.let {
            return it
        }
        val logsFeature = sdkCore.getFeature(Feature.LOGS_FEATURE_NAME)
            ?.unwrap<StorageBackedFeature>()
        return if (logsFeature != null) {
            WebViewLogsFeature(sdkCore, logsFeature.requestFactory)
                .apply { sdkCore.registerFeature(this) }
        } else {
            sdkCore.internalLogger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                { LOGS_FEATURE_MISSING_INFO }
            )
            null
        }
    }

    @InternalApi
    @Suppress(
        "UndocumentedPublicClass",
        "UndocumentedPublicFunction",
        "ClassName",
        "ClassNaming"
    )
    class _InternalWebViewProxy(sdkCore: SdkCore, webViewId: String? = null) {
        internal val consumer = buildWebViewEventConsumer(
            sdkCore as FeatureSdkCore,
            WebViewLogEventConsumer.DEFAULT_SAMPLE_RATE,
            webViewId
        )

        fun consumeWebviewEvent(event: String) {
            consumer.consume(event)
        }
    }

    internal const val SESSION_REPLAY_MASK_NONE_PRIVACY = "allow"
    internal const val SESSION_REPLAY_MASK_INPUTS_PRIVACY = "mask_user_input"
    internal const val SESSION_REPLAY_MASK_ALL_PRIVACY = "mask"

    internal const val SESSION_REPLAY_MASK_NONE_TOUCH_PRIVACY = "show"
    internal const val SESSION_REPLAY_MASK_ALL_TOUCH_PRIVACY = "hide"
    internal const val SESSION_REPLAY_MASK_NONE_IMAGE_PRIVACY = "mask_none"
    internal const val SESSION_REPLAY_MASK_ALL_IMAGE_PRIVACY = "mask_all"
    internal const val SESSION_REPLAY_MASK_NONE_TEXT_PRIVACY = "mask_sensitive_inputs"
    internal const val SESSION_REPLAY_MASK_INPUTS_TEXT_PRIVACY = "mask_all_inputs"
    internal const val SESSION_REPLAY_MASK_ALL_TEXT_PRIVACY = "mask_all"

    internal const val SESSION_REPLAY_TEXT_AND_INPUT_PRIVACY_KEY = "session_replay_text_and_input_privacy"
    internal const val SESSION_REPLAY_IMAGE_PRIVACY_KEY = "session_replay_image_privacy"
    internal const val SESSION_REPLAY_TOUCH_PRIVACY_KEY = "session_replay_touch_privacy"

    internal const val JAVA_SCRIPT_NOT_ENABLED_WARNING_MESSAGE =
        "You are trying to enable the WebView " +
            "tracking but the java script capability was not enabled for the given WebView."
    internal const val DATADOG_EVENT_BRIDGE_NAME = "DatadogEventBridge"

    internal const val RUM_FEATURE_MISSING_INFO =
        "RUM feature is not registered, will ignore RUM events from WebView."
    internal const val LOGS_FEATURE_MISSING_INFO =
        "Logs feature is not registered, will ignore Log events from WebView."
    internal const val SESSION_REPLAY_FEATURE_MISSING_INFO =
        "Session replay feature is not registered, will ignore replay records from WebView."
}
