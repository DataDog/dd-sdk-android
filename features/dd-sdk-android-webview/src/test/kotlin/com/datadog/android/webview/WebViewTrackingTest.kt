/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview

import android.webkit.WebSettings
import android.webkit.WebView
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.context.ProcessInfo
import com.datadog.android.api.context.UserInfo
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.net.RequestFactory
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.NoOpDataWriter
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumSessionState
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.datadog.android.webview.internal.DatadogEventBridge
import com.datadog.android.webview.internal.MixedWebViewEventConsumer
import com.datadog.android.webview.internal.NoOpWebViewEventConsumer
import com.datadog.android.webview.internal.log.WebViewLogEventConsumer
import com.datadog.android.webview.internal.log.WebViewLogsFeature
import com.datadog.android.webview.internal.profiling.WebViewProfilingDataWriter
import com.datadog.android.webview.internal.profiling.WebViewProfilingEventConsumer
import com.datadog.android.webview.internal.profiling.WebViewProfilingFeature
import com.datadog.android.webview.internal.profiling.WebViewProfilingRequestFactory
import com.datadog.android.webview.internal.replay.WebViewReplayEventConsumer
import com.datadog.android.webview.internal.replay.WebViewReplayFeature
import com.datadog.android.webview.internal.rum.WebViewRumEventConsumer
import com.datadog.android.webview.internal.rum.WebViewRumFeature
import com.google.gson.JsonObject
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.net.URL
import java.util.concurrent.ExecutorService

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class WebViewTrackingTest {

    @Mock
    lateinit var mockCore: InternalSdkCore

    @Mock
    lateinit var mockPersistenceExecutor: ExecutorService

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockRumFeatureScope: FeatureScope

    @Mock
    lateinit var mockLogsFeatureScope: FeatureScope

    @Mock
    lateinit var mockRumFeature: StorageBackedFeature

    @Mock
    lateinit var mockLogsFeature: StorageBackedFeature

    @Mock
    lateinit var mockReplayFeature: StorageBackedFeature

    @Mock
    lateinit var mockRumRequestFactory: RequestFactory

    @Mock
    lateinit var mockLogsRequestFactory: RequestFactory

    @Mock
    lateinit var mockReplayRequestFactory: RequestFactory

    @Mock
    lateinit var mockWebView: WebView

    @Mock
    lateinit var mockReplayFeatureScope: FeatureScope

    @StringForgery
    lateinit var fakeService: String

    @StringForgery
    lateinit var fakeVersion: String

    @StringForgery
    lateinit var fakeSdkVersion: String

    @StringForgery
    lateinit var fakeEnv: String

    @StringForgery
    lateinit var fakeVariant: String

    @Mock
    lateinit var mockDatadogContext: DatadogContext

    @BeforeEach
    fun `set up`() {
        whenever(
            mockCore.getFeature(Feature.RUM_FEATURE_NAME)
        ) doReturn mockRumFeatureScope
        whenever(
            mockCore.getFeature(Feature.LOGS_FEATURE_NAME)
        ) doReturn mockLogsFeatureScope
        whenever(
            mockCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME)
        ) doReturn mockReplayFeatureScope
        whenever(
            mockRumFeatureScope.unwrap<StorageBackedFeature>()
        ) doReturn mockRumFeature
        whenever(
            mockLogsFeatureScope.unwrap<StorageBackedFeature>()
        ) doReturn mockLogsFeature
        whenever(
            mockReplayFeatureScope.unwrap<StorageBackedFeature>()
        ) doReturn mockReplayFeature
        whenever(mockCore.internalLogger) doReturn mockInternalLogger
        whenever(mockCore.timeProvider) doReturn mock()
        whenever(mockCore.getPersistenceExecutorService()) doReturn mockPersistenceExecutor

        whenever(mockRumFeature.requestFactory) doReturn mockRumRequestFactory
        whenever(mockLogsFeature.requestFactory) doReturn mockLogsRequestFactory
        whenever(mockReplayFeature.requestFactory) doReturn mockReplayRequestFactory

        val mockWebViewSettings = mock<WebSettings>()
        whenever(mockWebViewSettings.javaScriptEnabled) doReturn true
        whenever(mockWebView.settings) doReturn mockWebViewSettings

        whenever(mockDatadogContext.service) doReturn fakeService
        whenever(mockDatadogContext.version) doReturn fakeVersion
        whenever(mockDatadogContext.sdkVersion) doReturn fakeSdkVersion
        whenever(mockDatadogContext.env) doReturn fakeEnv
        whenever(mockDatadogContext.variant) doReturn fakeVariant
    }

    @Test
    fun `M attach the bridge W enable`(@Forgery fakeUrls: List<URL>) {
        // Given
        val fakeHosts = fakeUrls.map { it.host }
        val mockSettings: WebSettings = mock {
            whenever(it.javaScriptEnabled).thenReturn(true)
        }
        val mockWebView: WebView = mock {
            whenever(it.settings).thenReturn(mockSettings)
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<Any> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            assertThat(firstValue).isInstanceOf(DatadogEventBridge::class.java)
        }
    }

    @Test
    fun `M consume bridge events on persistence executor W enable`(@Forgery fakeUrls: List<URL>) {
        // When
        WebViewTracking.enable(mockWebView, fakeUrls.map { it.host }, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(capture(), eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME))
            assertThat(firstValue.consumeExecutor).isSameAs(mockPersistenceExecutor)
        }
    }

    @Test
    fun `M send telemetry W enable`(@Forgery fakeUrls: List<URL>) {
        // Given
        val fakeHosts = fakeUrls.map { it.host }
        val mockSettings: WebSettings = mock {
            whenever(it.javaScriptEnabled).thenReturn(true)
        }
        val mockWebView: WebView = mock {
            whenever(it.settings).thenReturn(mockSettings)
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<() -> InternalTelemetryEvent.ApiUsage> {
            verify(mockInternalLogger).logApiUsage(
                any(),
                capture()
            )
            assertThat(firstValue()).isInstanceOf(InternalTelemetryEvent.ApiUsage.TrackWebView::class.java)
        }
    }

    @Test
    fun `M convert to correct legacy privacy W enable { allow }`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val mockSrFeatureContext = mapOf<String, Any>(
            WebViewTracking.SESSION_REPLAY_TEXT_AND_INPUT_PRIVACY_KEY
                to WebViewTracking.SESSION_REPLAY_MASK_NONE_TEXT_PRIVACY,
            WebViewTracking.SESSION_REPLAY_TOUCH_PRIVACY_KEY
                to WebViewTracking.SESSION_REPLAY_MASK_NONE_TOUCH_PRIVACY,
            WebViewTracking.SESSION_REPLAY_IMAGE_PRIVACY_KEY
                to WebViewTracking.SESSION_REPLAY_MASK_NONE_IMAGE_PRIVACY
        )
        whenever(mockCore.getFeatureContext(Feature.SESSION_REPLAY_FEATURE_NAME, false)) doReturn
            mockSrFeatureContext
        val fakeHosts = fakeUrls.map { it.host }
        val mockSettings = mock<WebSettings> {
            whenever(it.javaScriptEnabled).thenReturn(true)
        }
        val mockWebView = mock<WebView> {
            whenever(it.settings).thenReturn(mockSettings)
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            assertThat(
                firstValue.getPrivacyLevel()
            ).isEqualTo(WebViewTracking.SESSION_REPLAY_MASK_NONE_PRIVACY)
        }
    }

    @Test
    fun `M convert to correct legacy privacy W enable { mask_input }`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val mockSrFeatureContext = mapOf<String, Any>(
            WebViewTracking.SESSION_REPLAY_TEXT_AND_INPUT_PRIVACY_KEY
                to WebViewTracking.SESSION_REPLAY_MASK_INPUTS_TEXT_PRIVACY,
            WebViewTracking.SESSION_REPLAY_TOUCH_PRIVACY_KEY
                to WebViewTracking.SESSION_REPLAY_MASK_NONE_TOUCH_PRIVACY,
            WebViewTracking.SESSION_REPLAY_IMAGE_PRIVACY_KEY
                to WebViewTracking.SESSION_REPLAY_MASK_NONE_IMAGE_PRIVACY
        )
        whenever(mockCore.getFeatureContext(Feature.SESSION_REPLAY_FEATURE_NAME, false)) doReturn
            mockSrFeatureContext
        val fakeHosts = fakeUrls.map { it.host }
        val mockSettings = mock<WebSettings> {
            whenever(it.javaScriptEnabled).thenReturn(true)
        }
        val mockWebView = mock<WebView> {
            whenever(it.settings).thenReturn(mockSettings)
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            assertThat(
                firstValue.getPrivacyLevel()
            ).isEqualTo(WebViewTracking.SESSION_REPLAY_MASK_INPUTS_PRIVACY)
        }
    }

    @Test
    fun `M convert to correct legacy privacy W enable { mask_all }`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val mockSrFeatureContext = mapOf<String, Any>(
            WebViewTracking.SESSION_REPLAY_TEXT_AND_INPUT_PRIVACY_KEY
                to WebViewTracking.SESSION_REPLAY_MASK_ALL_TEXT_PRIVACY,
            WebViewTracking.SESSION_REPLAY_TOUCH_PRIVACY_KEY
                to WebViewTracking.SESSION_REPLAY_MASK_NONE_TOUCH_PRIVACY,
            WebViewTracking.SESSION_REPLAY_IMAGE_PRIVACY_KEY
                to WebViewTracking.SESSION_REPLAY_MASK_NONE_IMAGE_PRIVACY
        )
        whenever(mockCore.getFeatureContext(Feature.SESSION_REPLAY_FEATURE_NAME, false)) doReturn
            mockSrFeatureContext
        val fakeHosts = fakeUrls.map { it.host }
        val mockSettings = mock<WebSettings> {
            whenever(it.javaScriptEnabled).thenReturn(true)
        }
        val mockWebView = mock<WebView> {
            whenever(it.settings).thenReturn(mockSettings)
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            assertThat(
                firstValue.getPrivacyLevel()
            ).isEqualTo(WebViewTracking.SESSION_REPLAY_MASK_ALL_PRIVACY)
        }
    }

    @Test
    fun `M used the default SR privacy level W enable {privacy level not provided}`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val mockSrFeatureContext = mapOf<String, Any>()
        whenever(mockCore.getFeatureContext(Feature.SESSION_REPLAY_FEATURE_NAME, false)) doReturn
            mockSrFeatureContext
        val fakeHosts = fakeUrls.map { it.host }
        val mockSettings = mock<WebSettings> {
            whenever(it.javaScriptEnabled).thenReturn(true)
        }
        val mockWebView = mock<WebView> {
            whenever(it.settings).thenReturn(mockSettings)
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            assertThat(firstValue.getPrivacyLevel())
                .isEqualTo(WebViewTracking.SESSION_REPLAY_MASK_ALL_PRIVACY)
        }
    }

    @Test
    fun `M attach the bridge and send a warn log W enable { javascript not enabled }`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val fakeHosts = fakeUrls.map { it.host }
        val mockSettings: WebSettings = mock {
            whenever(it.javaScriptEnabled).thenReturn(false)
        }
        val mockWebView: WebView = mock {
            whenever(it.settings).thenReturn(mockSettings)
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<Any> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            assertThat(firstValue).isInstanceOf(DatadogEventBridge::class.java)
        }
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            WebViewTracking.JAVA_SCRIPT_NOT_ENABLED_WARNING_MESSAGE
        )
    }

    @Test
    fun `M pass valid hosts and wildcard patterns to the bridge W enable { wildcard patterns }`() {
        // Given
        val fakeAllowedHosts = listOf("*.example.com", "preview-*.shopist.io", "example.net")
        val mockSettings: WebSettings = mock {
            whenever(it.javaScriptEnabled).thenReturn(true)
        }
        val mockWebView: WebView = mock {
            whenever(it.settings).thenReturn(mockSettings)
        }

        // When
        WebViewTracking.enable(mockWebView, fakeAllowedHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            assertThat(firstValue.getAllowedWebViewHosts())
                .isEqualTo("[\"example.net\",\"*.example.com\",\"preview-*.shopist.io\"]")
        }
    }

    @Test
    fun `M create a default WebEventConsumer W enable()`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val fakeHosts = fakeUrls.map { it.host }
        whenever(mockCore.registerFeature(any())) doAnswer {
            val feature = it.getArgument<Feature>(0)
            feature.onInitialize(mock())
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            val consumer = lastValue.webViewEventConsumer
            assertThat(consumer).isInstanceOf(MixedWebViewEventConsumer::class.java)
            val mixedConsumer = consumer as MixedWebViewEventConsumer
            assertThat(mixedConsumer.logsEventConsumer)
                .isInstanceOf(WebViewLogEventConsumer::class.java)
            assertThat(mixedConsumer.rumEventConsumer)
                .isInstanceOf(WebViewRumEventConsumer::class.java)
            assertThat(mixedConsumer.replayEventConsumer)
                .isInstanceOf(WebViewReplayEventConsumer::class.java)
            assertThat(mixedConsumer.profilingEventConsumer)
                .isInstanceOf(WebViewProfilingEventConsumer::class.java)
            assertThat((mixedConsumer.profilingEventConsumer as WebViewProfilingEventConsumer).dataWriter)
                .isInstanceOf(WebViewProfilingDataWriter::class.java)

            argumentCaptor<Feature> {
                verify(mockCore, times(4)).registerFeature(capture())

                val webViewRumFeature = firstValue
                val webViewLogsFeature = secondValue
                val webViewReplayFeature = thirdValue
                val webViewProfilingFeature = allValues[3]

                assertThat((webViewRumFeature as WebViewRumFeature).requestFactory)
                    .isSameAs(mockRumRequestFactory)
                assertThat((webViewLogsFeature as WebViewLogsFeature).requestFactory)
                    .isSameAs(mockLogsRequestFactory)
                assertThat((webViewReplayFeature as WebViewReplayFeature).requestFactory)
                    .isSameAs(mockReplayRequestFactory)
                assertThat((webViewProfilingFeature as WebViewProfilingFeature).requestFactory)
                    .isInstanceOf(WebViewProfilingRequestFactory::class.java)
            }
        }
    }

    @Test
    fun `M share the same TimestampOffsetProvider W enable()`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val fakeHosts = fakeUrls.map { it.host }
        whenever(mockCore.registerFeature(any())) doAnswer {
            val feature = it.getArgument<Feature>(0)
            feature.onInitialize(mock())
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            val consumer = lastValue.webViewEventConsumer
            assertThat(consumer).isInstanceOf(MixedWebViewEventConsumer::class.java)
            val mixedConsumer = consumer as MixedWebViewEventConsumer
            assertThat(mixedConsumer.rumEventConsumer)
                .isInstanceOf(WebViewRumEventConsumer::class.java)
            assertThat(mixedConsumer.replayEventConsumer)
                .isInstanceOf(WebViewReplayEventConsumer::class.java)
            val webViewReplayEventConsumer = mixedConsumer.replayEventConsumer
                as WebViewReplayEventConsumer
            val webViewRumEventConsumer = mixedConsumer.rumEventConsumer
                as WebViewRumEventConsumer
            assertThat(webViewReplayEventConsumer.webViewReplayEventMapper.offsetProvider)
                .isSameAs(webViewRumEventConsumer.offsetProvider)
        }
    }

    @Test
    fun `M create a default WebEventConsumer W enable() {RUM feature is not registered}`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val fakeHosts = fakeUrls.map { it.host }
        whenever(mockCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn null
        whenever(mockCore.registerFeature(any())) doAnswer {
            val feature = it.getArgument<Feature>(0)
            feature.onInitialize(mock())
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            val consumer = lastValue.webViewEventConsumer
            assertThat(consumer).isInstanceOf(MixedWebViewEventConsumer::class.java)
            val mixedConsumer = consumer as MixedWebViewEventConsumer
            assertThat(mixedConsumer.logsEventConsumer)
                .isInstanceOf(WebViewLogEventConsumer::class.java)
            assertThat((mixedConsumer.logsEventConsumer as WebViewLogEventConsumer).userLogsWriter)
                .isNotInstanceOf(NoOpDataWriter::class.java)
            assertThat(mixedConsumer.rumEventConsumer)
                .isInstanceOf(WebViewRumEventConsumer::class.java)
            assertThat((mixedConsumer.rumEventConsumer as WebViewRumEventConsumer).dataWriter)
                .isInstanceOf(NoOpDataWriter::class.java)
            assertThat(mixedConsumer.profilingEventConsumer)
                .isInstanceOf(WebViewProfilingEventConsumer::class.java)
            assertThat((mixedConsumer.profilingEventConsumer as WebViewProfilingEventConsumer).dataWriter)
                .isInstanceOf(NoOpDataWriter::class.java)

            argumentCaptor<Feature> {
                verify(mockCore, times(2)).registerFeature(capture())

                val webViewLogsFeature = firstValue
                val webViewReplayFeature = secondValue

                assertThat((webViewLogsFeature as WebViewLogsFeature).requestFactory)
                    .isSameAs(mockLogsRequestFactory)
                assertThat((webViewReplayFeature as WebViewReplayFeature).requestFactory)
                    .isSameAs(mockReplayRequestFactory)
            }

            mockInternalLogger.verifyLog(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                WebViewTracking.RUM_FEATURE_MISSING_INFO
            )
        }
    }

    @Test
    fun `M create a default WebEventConsumer W init() {Logs feature is not registered}`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val fakeHosts = fakeUrls.map { it.host }
        whenever(mockCore.getFeature(Feature.LOGS_FEATURE_NAME)) doReturn null
        whenever(mockCore.registerFeature(any())) doAnswer {
            val feature = it.getArgument<Feature>(0)
            feature.onInitialize(mock())
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            val consumer = lastValue.webViewEventConsumer
            assertThat(consumer).isInstanceOf(MixedWebViewEventConsumer::class.java)
            val mixedConsumer = consumer as MixedWebViewEventConsumer
            assertThat(mixedConsumer.logsEventConsumer)
                .isInstanceOf(WebViewLogEventConsumer::class.java)
            assertThat((mixedConsumer.logsEventConsumer as WebViewLogEventConsumer).userLogsWriter)
                .isInstanceOf(NoOpDataWriter::class.java)
            assertThat(mixedConsumer.rumEventConsumer)
                .isInstanceOf(WebViewRumEventConsumer::class.java)
            assertThat((mixedConsumer.rumEventConsumer as WebViewRumEventConsumer).dataWriter)
                .isNotInstanceOf(NoOpDataWriter::class.java)

            argumentCaptor<Feature> {
                verify(mockCore, times(3)).registerFeature(capture())

                val webViewRumFeature = firstValue
                val webViewReplayFeature = secondValue
                val webViewProfilingFeature = thirdValue

                assertThat((webViewRumFeature as WebViewRumFeature).requestFactory)
                    .isSameAs(mockRumRequestFactory)
                assertThat((webViewReplayFeature as WebViewReplayFeature).requestFactory)
                    .isSameAs(mockReplayRequestFactory)
                assertThat((webViewProfilingFeature as WebViewProfilingFeature).requestFactory)
                    .isInstanceOf(WebViewProfilingRequestFactory::class.java)
            }

            mockInternalLogger.verifyLog(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                WebViewTracking.LOGS_FEATURE_MISSING_INFO
            )
        }
    }

    @Test
    fun `M create a default WebEventConsumer W init() { SR feature not registered }()`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val fakeHosts = fakeUrls.map { it.host }
        whenever(mockCore.registerFeature(any())) doAnswer {
            val feature = it.getArgument<Feature>(0)
            feature.onInitialize(mock())
        }
        whenever(mockCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME)) doReturn null

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            val consumer = lastValue.webViewEventConsumer
            assertThat(consumer).isInstanceOf(MixedWebViewEventConsumer::class.java)
            val mixedConsumer = consumer as MixedWebViewEventConsumer
            assertThat(mixedConsumer.logsEventConsumer)
                .isInstanceOf(WebViewLogEventConsumer::class.java)
            assertThat(mixedConsumer.rumEventConsumer)
                .isInstanceOf(WebViewRumEventConsumer::class.java)
            assertThat((mixedConsumer.replayEventConsumer as WebViewReplayEventConsumer).dataWriter)
                .isInstanceOf(NoOpDataWriter::class.java)

            argumentCaptor<Feature> {
                verify(mockCore, times(3)).registerFeature(capture())

                val webViewRumFeature = firstValue
                val webViewLogsFeature = secondValue
                val webViewProfilingFeature = thirdValue
                assertThat((webViewRumFeature as WebViewRumFeature).requestFactory)
                    .isSameAs(mockRumRequestFactory)
                assertThat((webViewLogsFeature as WebViewLogsFeature).requestFactory)
                    .isSameAs(mockLogsRequestFactory)
                assertThat((webViewProfilingFeature as WebViewProfilingFeature).requestFactory)
                    .isInstanceOf(WebViewProfilingRequestFactory::class.java)
            }

            mockInternalLogger.verifyLog(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                WebViewTracking.SESSION_REPLAY_FEATURE_MISSING_INFO
            )
        }
    }

    @Test
    fun `M create a default NoOpEventConsumer W init() {Logs and Rum feature is not registered}`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val fakeHosts = fakeUrls.map { it.host }
        whenever(mockCore.getFeature(Feature.LOGS_FEATURE_NAME)) doReturn null
        whenever(mockCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn null
        whenever(mockCore.registerFeature(any())) doAnswer {
            val feature = it.getArgument<Feature>(0)
            feature.onInitialize(mock())
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            val consumer = lastValue.webViewEventConsumer
            assertThat(consumer).isInstanceOf(NoOpWebViewEventConsumer::class.java)
        }
    }

    @Test
    fun `M pass web view event to RumWebEventConsumer W consumeWebViewEvent()`(
        @Forgery fakeRumContext: RumContext,
        forge: Forge
    ) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        val fakeRumEventType = forge.anElementFrom(WebViewRumEventConsumer.RUM_EVENT_TYPES)
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, fakeRumEventType)
        val fakeAnonymousId = forge.anAlphabeticalString()
        val fakeUserInfo = UserInfo(anonymousId = fakeAnonymousId)
        val fakeProcessInfo = ProcessInfo(isMainProcess = forge.aBool())
        val mockWebViewRumFeature = mock<FeatureScope>()
        val mockWebViewLogsFeature = mock<FeatureScope>()
        val expectedEvent = fakeBundledEvent.deepCopy().apply {
            add("container", JsonObject().apply { addProperty("source", "android") })
            add("application", JsonObject().apply { addProperty("id", fakeRumContext.applicationId) })
            add(
                "session",
                JsonObject().apply {
                    addProperty("id", fakeRumContext.sessionId)
                    addProperty("is_main_process", fakeProcessInfo.isMainProcess)
                    addProperty("has_timeseries", fakeRumContext.hasTimeseries)
                }
            )
            add("usr", JsonObject().apply { addProperty("anonymous_id", fakeAnonymousId) })
            addProperty(
                "ddtags",
                "service:$fakeService,version:$fakeVersion,sdk_version:$fakeSdkVersion," +
                    "env:$fakeEnv,variant:$fakeVariant"
            )
        }

        whenever(
            mockCore.getFeature(Feature.WEB_RUM_FEATURE_NAME)
        ) doReturn mockWebViewRumFeature
        whenever(
            mockCore.getFeature(Feature.WEB_LOGS_FEATURE_NAME)
        ) doReturn mockWebViewLogsFeature

        whenever(mockCore.registerFeature(any())) doAnswer {
            val feature = it.getArgument<Feature>(0)
            feature.onInitialize(mock())
        }
        val fakeFeaturesContext = mapOf(
            Feature.RUM_FEATURE_NAME to mapOf(
                FeatureContextKeys.RUM_CONTEXT to fakeRumContext.copy(sessionState = RumSessionState.TRACKED)
            )
        )
        whenever(mockDatadogContext.featuresContext) doReturn fakeFeaturesContext
        whenever(mockDatadogContext.userInfo) doReturn fakeUserInfo
        whenever(mockDatadogContext.processInfo) doReturn fakeProcessInfo
        val mockEventBatchWriter = mock<EventBatchWriter>()
        val mockEventWriteScope = mock<EventWriteScope>()
        whenever(mockEventWriteScope.invoke(any())) doAnswer {
            val callback = it.getArgument<(EventBatchWriter) -> Unit>(0)
            callback(mockEventBatchWriter)
        }
        val proxy = WebViewTracking._InternalWebViewProxy(
            mockCore,
            System.identityHashCode(mockWebView).toString()
        )

        // When
        proxy.consumeWebviewEvent(fakeWebEvent.toString())
        argumentCaptor<(DatadogContext, EventWriteScope) -> Unit> {
            verify(mockWebViewRumFeature).withWriteContext(
                eq(
                    setOf(
                        Feature.RUM_FEATURE_NAME,
                        Feature.SESSION_REPLAY_FEATURE_NAME,
                        Feature.TRACING_FEATURE_NAME
                    )
                ),
                capture()
            )
            firstValue(mockDatadogContext, mockEventWriteScope)
        }

        // Then
        argumentCaptor<RawBatchEvent> {
            verify(mockEventBatchWriter).write(capture(), isNull(), eq(EventType.DEFAULT))
            val capturedJson = String(firstValue.data, Charsets.UTF_8)
            assertThat(capturedJson).isEqualTo(expectedEvent.toString())
        }
    }

    @Test
    fun `M reuse existing WebViewProfilingFeature W enable() { already registered }`(
        @Forgery fakeUrls: List<URL>
    ) {
        // Given
        val fakeHosts = fakeUrls.map { it.host }
        val existingProfilingFeature = WebViewProfilingFeature(
            WebViewProfilingRequestFactory(mockInternalLogger)
        ).apply { onInitialize(mock()) }
        val mockWebProfilingFeatureScope = mock<FeatureScope>()
        whenever(
            mockCore.getFeature(Feature.WEB_PROFILING_FEATURE_NAME)
        ) doReturn mockWebProfilingFeatureScope
        whenever(
            mockWebProfilingFeatureScope.unwrap<StorageBackedFeature>()
        ) doReturn existingProfilingFeature
        whenever(mockCore.registerFeature(any())) doAnswer {
            val feature = it.getArgument<Feature>(0)
            feature.onInitialize(mock())
        }

        // When
        WebViewTracking.enable(mockWebView, fakeHosts, sdkCore = mockCore)

        // Then
        argumentCaptor<DatadogEventBridge> {
            verify(mockWebView).addJavascriptInterface(
                capture(),
                eq(WebViewTracking.DATADOG_EVENT_BRIDGE_NAME)
            )
            val mixedConsumer = lastValue.webViewEventConsumer as MixedWebViewEventConsumer
            val profilingConsumer = mixedConsumer.profilingEventConsumer as WebViewProfilingEventConsumer
            assertThat(profilingConsumer.dataWriter).isSameAs(existingProfilingFeature.dataWriter)
        }
        argumentCaptor<Feature> {
            verify(mockCore, times(3)).registerFeature(capture())
            assertThat(allValues).noneMatch { it is WebViewProfilingFeature }
        }
    }

    @Test
    fun `M use a NoOpWebViewReplayEventConsumer W consumeWebViewEvent{WebView id is missing}`() {
        // When
        val proxy = WebViewTracking._InternalWebViewProxy(mockCore)

        // When
        assertThat((proxy.consumer as MixedWebViewEventConsumer).replayEventConsumer)
            .isInstanceOf(NoOpWebViewEventConsumer::class.java)
    }

    private fun bundleWebEvent(
        fakeBundledEvent: JsonObject?,
        eventType: String?
    ): JsonObject {
        val fakeWebEvent = JsonObject()
        fakeBundledEvent?.let {
            fakeWebEvent.add(MixedWebViewEventConsumer.EVENT_KEY, it)
        }
        eventType?.let {
            fakeWebEvent.addProperty(MixedWebViewEventConsumer.EVENT_TYPE_KEY, it)
        }
        return fakeWebEvent
    }
}
