/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.core.sampling.Sampler
import com.datadog.android.internal.network.HttpSpec
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.okhttp.internal.RumResourceAttributesProviderCompatibilityAdapter
import com.datadog.android.okhttp.internal.buildResourceId
import com.datadog.android.okhttp.internal.isStreaming
import com.datadog.android.okhttp.internal.mimeType
import com.datadog.android.okhttp.internal.toHttpRequestInfo
import com.datadog.android.okhttp.internal.toHttpResponseInfo
import com.datadog.android.okhttp.internal.toOkHttpRequest
import com.datadog.android.okhttp.trace.TracedRequestListener
import com.datadog.android.okhttp.trace.TracingInterceptor
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.NoOpRumResourceAttributesProvider
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumMonitor
import com.datadog.android.rum.RumResourceAttributesProvider
import com.datadog.android.rum.RumResourceKind
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum._RumInternalProxy
import com.datadog.android.rum.internal.monitor.AdvancedNetworkRumMonitor
import com.datadog.android.rum.internal.net.GraphQLOperationTracker
import com.datadog.android.rum.internal.net.reportNetworkInstrumentationConfigured
import com.datadog.android.rum.resource.ResourceHeadersExtractor
import com.datadog.android.rum.tracking.ViewTrackingStrategy
import com.datadog.android.trace.DeterministicTraceSampler
import com.datadog.android.trace.TraceContextInjection
import com.datadog.android.trace.TracingHeaderType
import com.datadog.android.trace.api.span.DatadogSpan
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.android.trace.internal._TraceInternalProxy
import com.datadog.android.trace.internal.net.SessionRebasedSampler
import com.datadog.android.trace.internal.net.effectiveSampleRate
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException
import java.util.Locale
import java.util.UUID

/**
 * Provides automatic RUM & APM integration for [OkHttpClient] by way of the [Interceptor] system.
 *
 * For RUM integration: this interceptor will log the request as a RUM Resource, and fill the
 * request information (url, method, status code, optional error). Note that RUM Resources are only
 * tracked when a view is active. You can use one of the existing [ViewTrackingStrategy] when
 * configuring the SDK (see [com.datadog.android.rum.RumConfiguration.Builder.useViewTrackingStrategy]) or start a view
 * manually (see [RumMonitor.startView]).
 *
 * For APM integration: This interceptor will create a [DatadogSpan] around the request and fill the
 * request information (url, method, status code, optional error). It will also propagate the span
 * and trace information in the request header to link it with backend spans.
 *
 * Note: If you want to get more insights on the network requests (such as redirections), you can also add
 * [TracingInterceptor] interceptor as a Network level interceptor.
 *
 * To use:
 * ```
 *    val tracedHostsWithHeaderType = mapOf("example.com" to setOf(
 *                 TracingHeaderType.DATADOG,
 *                 TracingHeaderType.TRACECONTEXT),
 *             "example.eu" to  setOf(
 *                 TracingHeaderType.DATADOG,
 *                 TracingHeaderType.TRACECONTEXT))
 *     val client = OkHttpClient.Builder()
 *         .addInterceptor(DatadogInterceptor.Builder(tracedHostsWithHeaderType).build())
 *         // Optionally to get information about redirections and retries
 *         // .addNetworkInterceptor(TracingInterceptor.Builder(tracedHostsWithHeaderType).build())
 *         .build()
 * ```
 */
@Suppress("TooManyFunctions")
open class DatadogInterceptor internal constructor(
    sdkInstanceName: String?,
    tracedHosts: Map<String, Set<TracingHeaderType>>,
    tracedRequestListener: TracedRequestListener,
    rumResourceAttributesProvider: RumResourceAttributesProvider,
    traceSampler: Sampler<DatadogSpan>,
    traceContextInjection: TraceContextInjection,
    redacted404ResourceName: Boolean,
    localTracerFactory: (SdkCore, Set<TracingHeaderType>) -> DatadogTracer,
    globalTracerProvider: () -> DatadogTracer?,
    internal val resourceHeadersExtractor: ResourceHeadersExtractor? = null,
    defaultTracerCheck: (DatadogTracer) -> Boolean = _TraceInternalProxy::isDefaultTracer
) : TracingInterceptor(
    sdkInstanceName,
    tracedHosts,
    tracedRequestListener,
    ORIGIN_RUM,
    traceSampler,
    traceContextInjection,
    redacted404ResourceName,
    localTracerFactory,
    globalTracerProvider,
    defaultTracerCheck
) {
    internal val rumResourceAttributesProvider: RumResourceAttributesProvider =
        rumResourceAttributesProvider as? NoOpRumResourceAttributesProvider
            ?: RumResourceAttributesProviderCompatibilityAdapter(
                delegate = rumResourceAttributesProvider,
                sdkReference = sdkCoreReference
            )

    private val graphQLOperationTracker = GraphQLOperationTracker(sdkCoreReference)

    // region Interceptor

    /** @inheritdoc */
    @WorkerThread
    override fun intercept(chain: Interceptor.Chain): Response {
        val sdkCore = sdkCoreReference.get() as? FeatureSdkCore
        val internalLogger = sdkCore?.internalLogger ?: InternalLogger.UNBOUND
        val rumFeature = sdkCore?.getFeature(Feature.RUM_FEATURE_NAME)

        val originalRequest = chain.request()
        val request = originalRequest.newBuilder()
            .apply {
                @Suppress("UnsafeThirdPartyFunctionCall") // ClassCastException can't happen here.
                tag(UUID::class.java, UUID.randomUUID())
            }
            .safeBuild()
            ?.let { graphQLOperationTracker.saveApolloData(it.toHttpRequestInfo(internalLogger)).toOkHttpRequest() }
            ?: originalRequest

        // The chain of an application interceptor never has a connection. A network interceptor gets
        // neither a cacheResponse nor a networkResponse, so no cache delivery is reported for it.
        if (chain.connection() != null) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { WARN_NETWORK_INTERCEPTOR },
                onlyOnce = true
            )
        }

        if (rumFeature != null) {
            val url = request.url.toString()
            val method = toHttpMethod(request.method, internalLogger)

            @Suppress("DEPRECATION")
            val requestId = request.buildResourceId(generateUuid = false)

            (GlobalRumMonitor.get(sdkCore) as? AdvancedNetworkRumMonitor)?.startResource(requestId, method, url)
        } else {
            val prefix = if (sdkInstanceName == null) {
                "Default SDK instance"
            } else {
                "SDK instance with name=$sdkInstanceName"
            }
            internalLogger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                { WARN_RUM_DISABLED.format(Locale.US, prefix) }
            )
        }

        return doIntercept(chain, request)
    }

    // endregion

    // region TracingInterceptor

    /** @inheritdoc */
    @WorkerThread
    override fun onRequestIntercepted(
        sdkCore: FeatureSdkCore,
        request: Request,
        span: DatadogSpan?,
        response: Response?,
        throwable: Throwable?
    ) {
        super.onRequestIntercepted(sdkCore, request, span, response, throwable)
        val rumFeature = sdkCore.getFeature(Feature.RUM_FEATURE_NAME)
        if (rumFeature != null) {
            if (response != null) {
                handleResponse(sdkCore, request, response, span, span != null)
            } else {
                handleThrowable(
                    sdkCore,
                    request,
                    throwable ?: IllegalStateException(ERROR_NO_RESPONSE)
                )
            }
        }
    }

    /** @inheritdoc */
    override fun canSendSpan(): Boolean {
        val rumFeature = (sdkCoreReference.get() as? FeatureSdkCore)
            ?.getFeature(Feature.RUM_FEATURE_NAME)
        return rumFeature == null
    }

    override fun onSdkInstanceReady(sdkCore: InternalSdkCore) {
        super.onSdkInstanceReady(sdkCore)
        (GlobalRumMonitor.get(sdkCore) as? AdvancedNetworkRumMonitor)?.reportNetworkInstrumentationConfigured(
            type = InternalTelemetryEvent.ApiUsage.NetworkInstrumentation.LibraryType.LEGACY_OKHTTP,
            resourceHeadersExtractor = resourceHeadersExtractor
        )
    }

    // endregion

    // region Internal

    @WorkerThread
    private fun handleResponse(
        sdkCore: FeatureSdkCore,
        request: Request,
        response: Response,
        span: DatadogSpan?,
        isSampled: Boolean
    ) {
        @Suppress("DEPRECATION")
        val requestId = request.buildResourceId(generateUuid = false)
        val statusCode = response.code
        val kind = when (val mimeType = response.header(HEADER_CT)) {
            null -> RumResourceKind.NATIVE
            else -> RumResourceKind.fromMimeType(mimeType)
        }
        val responseInfo = response.toHttpResponseInfo(sdkCore.internalLogger)
        val attributes = if (!isSampled || span == null) {
            emptyMap()
        } else {
            buildMap {
                put(RumAttributes.TRACE_ID, span.context().traceId.toHexString())
                put(RumAttributes.SPAN_ID, span.context().spanId.toString())
                put(
                    RumAttributes.RULE_PSR,
                    (traceSampler.effectiveSampleRate(span) ?: ZERO_SAMPLE_RATE) / ALL_IN_SAMPLE_RATE
                )
                putAll(
                    graphQLOperationTracker.loadApolloData(
                        request.toHttpRequestInfo(sdkCore.internalLogger),
                        responseInfo
                    )
                )
            }
        }

        val resourceHeaderAttributes = resourceHeadersExtractor?.let {
            _RumInternalProxy.toResourceAttributes(
                extractor = it,
                rawRequestHeaders = response.request.headers.toMultimap(),
                rawResponseHeaders = response.headers.toMultimap(),
                internalLogger = sdkCore.internalLogger
            )
        } ?: emptyMap()

        (GlobalRumMonitor.get(sdkCore) as? AdvancedNetworkRumMonitor)?.stopResource(
            requestId,
            statusCode,
            getBodyLength(response, sdkCore.internalLogger),
            kind,
            attributes +
                provideAttributes(sdkCore.internalLogger, request, response, null) +
                resourceHeaderAttributes +
                _RumInternalProxy.resolveCacheDeliveryAttributes(responseInfo)
        )
    }

    private fun Request.Builder.safeBuild(): Request? {
        return try {
            build()
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun handleThrowable(
        sdkCore: FeatureSdkCore,
        request: Request,
        throwable: Throwable
    ) {
        @Suppress("DEPRECATION")
        val requestId = request.buildResourceId(generateUuid = false)
        val method = request.method
        val url = request.url.toString()
        (GlobalRumMonitor.get(sdkCore) as? AdvancedNetworkRumMonitor)?.stopResourceWithError(
            requestId,
            null,
            ERROR_MSG_FORMAT.format(Locale.US, method, url),
            RumErrorSource.NETWORK,
            throwable,
            provideAttributes(sdkCore.internalLogger, request, null, throwable)
        )
    }

    private fun provideAttributes(
        internalLogger: InternalLogger,
        request: Request,
        response: Response?,
        throwable: Throwable?
    ): Map<String, Any?> {
        return try {
            @Suppress("DEPRECATION")
            rumResourceAttributesProvider.onProvideAttributes(request, response, throwable)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { ERROR_PROVIDE_ATTRIBUTES },
                e
            )
            emptyMap()
        }
    }

    private fun getBodyLength(response: Response, internalLogger: InternalLogger): Long? {
        return try {
            val body = response.body
            val contentType = body?.contentType()?.mimeType()
            if (body == null || response.isStreaming(contentType)) {
                return null
            }
            // if there is a Content-Length available, we can read it directly
            // however, OkHttp will drop Content-Length header if transparent compression is
            // used (since the value reported cannot be applied to decompressed body), so to be
            // able to still read it, we force decompression by calling peekBody - unless this is
            // binary media (image/video/audio/octet-stream), which is large and not worth buffering
            body.contentLengthOrNull() ?: if (HttpSpec.ContentType.isBinaryMedia(contentType)) {
                null
            } else {
                response.peekBody(MAX_BODY_PEEK).contentLengthOrNull()
            }
        } catch (e: IOException) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { ERROR_PEEK_BODY },
                e
            )
            null
        } catch (e: IllegalStateException) {
            // this happens if we cannot read body at all (ex. WebSocket, etc.), no need to report to telemetry
            internalLogger.log(
                InternalLogger.Level.ERROR,
                target = InternalLogger.Target.MAINTAINER,
                { ERROR_PEEK_BODY },
                e
            )
            null
        } catch (e: IllegalArgumentException) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
                { ERROR_PEEK_BODY },
                e
            )
            null
        }
    }

    private fun toHttpMethod(method: String, internalLogger: InternalLogger): RumResourceMethod {
        return when (method.uppercase(Locale.US)) {
            "GET" -> RumResourceMethod.GET
            "PUT" -> RumResourceMethod.PUT
            "PATCH" -> RumResourceMethod.PATCH
            "HEAD" -> RumResourceMethod.HEAD
            "DELETE" -> RumResourceMethod.DELETE
            "POST" -> RumResourceMethod.POST
            "TRACE" -> RumResourceMethod.TRACE
            "OPTIONS" -> RumResourceMethod.OPTIONS
            "CONNECT" -> RumResourceMethod.CONNECT
            else -> {
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                    { UNSUPPORTED_HTTP_METHOD.format(Locale.US, method) }
                )
                RumResourceMethod.GET
            }
        }
    }

    private fun ResponseBody.contentLengthOrNull(): Long? {
        return contentLength().let {
            if (it < 0L) null else it
        }
    }

    // endregion

    // region Builder

    /**
     * A Builder for the [DatadogInterceptor].
     * @param tracedHostsWithHeaderType a list of all the hosts and header types that you want to
     * be automatically tracked by this interceptor. If registering a [com.datadog.android.trace.GlobalDatadogTracer],
     * the tracer must be configured with [com.datadog.android.trace.api.tracer.DatadogTracerBuilder.withTracingHeadersTypes] containing all the necessary
     * header types configured for OkHttp tracking.
     * If no hosts are provided (via this argument or global configuration
     * [Configuration.Builder.setFirstPartyHosts] or [Configuration.Builder.setFirstPartyHostsWithHeaderType] )
     * the interceptor won't trace any OkHttp [Request], nor propagate tracing information to the backend.
     */
    class Builder(tracedHostsWithHeaderType: Map<String, Set<TracingHeaderType>>) :
        BaseBuilder<DatadogInterceptor, Builder>(tracedHostsWithHeaderType) {

        private var rumResourceAttributesProvider: RumResourceAttributesProvider = NoOpRumResourceAttributesProvider()
        private var resourceHeadersExtractor: ResourceHeadersExtractor? = null

        constructor(tracedHosts: List<String>) : this(
            tracedHosts.associateWith {
                setOf(
                    TracingHeaderType.DATADOG,
                    TracingHeaderType.TRACECONTEXT
                )
            }
        )

        internal override fun getThis(): Builder {
            return this
        }

        /**
         * Builds the [DatadogInterceptor].
         */
        override fun build(): DatadogInterceptor {
            val currentTraceSampler = traceSampler
            // Use exact-class match so subclasses of DeterministicTraceSampler are treated as
            // custom samplers and bypass rebasing, matching the setTraceSampler contract.
            val effectiveTraceSampler = if (currentTraceSampler::class == DeterministicTraceSampler::class) {
                SessionRebasedSampler(currentTraceSampler as DeterministicTraceSampler)
            } else {
                currentTraceSampler
            }
            return DatadogInterceptor(
                sdkInstanceName,
                tracedHostsWithHeaderType,
                tracedRequestListener,
                rumResourceAttributesProvider,
                effectiveTraceSampler,
                traceContextInjection,
                redacted404ResourceName,
                localTracerFactory,
                globalTracerProvider,
                resourceHeadersExtractor
            )
        }

        /**
         * Sets the [RumResourceAttributesProvider] to use to provide custom attributes to the RUM.
         * By default, it won't attach any custom attributes.
         * @param rumResourceAttributesProvider the [RumResourceAttributesProvider] to use.
         */
        fun setRumResourceAttributesProvider(rumResourceAttributesProvider: RumResourceAttributesProvider): Builder {
            this.rumResourceAttributesProvider = rumResourceAttributesProvider
            return this
        }

        /**
         * Enables capturing HTTP request and response headers in RUM Resource events.
         *
         * Sensitive headers matching the [ResourceHeadersExtractor.SECURITY_PATTERN] are automatically filtered out, even if specified in the [extractor].
         *
         * @param extractor the [ResourceHeadersExtractor] specifying which headers to capture.
         * Defaults to a configuration that captures common safe headers.
         * @return this builder for chaining.
         */
        fun trackResourceHeaders(
            extractor: ResourceHeadersExtractor = ResourceHeadersExtractor.Builder().build()
        ): Builder = apply { resourceHeadersExtractor = extractor }
    }

    // endregion

    internal companion object {
        internal const val WARN_RUM_DISABLED =
            "You set up a DatadogInterceptor for %s, but RUM features are disabled. " +
                "Make sure you initialized the Datadog SDK with a valid Application Id, " +
                "and that RUM features are enabled."

        internal const val WARN_NETWORK_INTERCEPTOR =
            "DatadogInterceptor is registered with addNetworkInterceptor(). OkHttp runs its cache " +
                "before network interceptors, so responses served from the cache are not tracked " +
                "and no cache status is reported. Each redirect is also tracked as a separate " +
                "resource. Register DatadogInterceptor with addInterceptor() instead."

        internal const val ERROR_NO_RESPONSE =
            "The request ended with no response nor any exception."

        internal const val ERROR_PEEK_BODY = "Unable to peek response body."

        internal const val ERROR_PROVIDE_ATTRIBUTES =
            "Failed to extract RUM resource attributes from RumResourceAttributesProvider."

        internal const val ERROR_MSG_FORMAT = "OkHttp request error %s %s"

        internal const val UNSUPPORTED_HTTP_METHOD =
            "Unsupported HTTP method %s reported by OkHttp instrumentation, using GET instead"

        internal const val ORIGIN_RUM = "rum"

        // We need to limit this value as the body will be loaded in memory
        private const val MAX_BODY_PEEK: Long = 512L * 1024L

        private const val ALL_IN_SAMPLE_RATE: Float = 100f
        private const val ZERO_SAMPLE_RATE: Float = 0f
    }
}
