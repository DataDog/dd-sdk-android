/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.net

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.instrumentation.network.HttpRequestInfo
import com.datadog.android.api.instrumentation.network.HttpResponseInfo
import com.datadog.android.api.instrumentation.network.MutableHttpRequestInfo
import com.datadog.android.api.instrumentation.network.peekBody
import com.datadog.android.api.instrumentation.network.tag
import com.datadog.android.core.SdkReference
import com.datadog.android.internal.network.GraphQLHeaders
import com.datadog.android.lint.InternalApi
import com.datadog.android.rum.RumAttributes

/**
 * For internal usage only.
 *
 * Carries the GraphQL operation of a request from its headers to the attributes of its RUM resource.
 * It is shared by the network instrumentations. `DatadogApolloInterceptor` describes the operation in
 * the internal [GraphQLHeaders] of the request: [saveApolloData] moves them to a request tag before the
 * request is sent, and [loadApolloData] reads the tag when the response is received.
 *
 * This class is stateless: everything known about a request is stored in the request itself.
 *
 * @param sdkCoreReference the reference to the SDK instance, which can be initialized after this class is created
 * @param graphQLExtractor reads the GraphQL data from the headers of a request and the body of a response
 */
@InternalApi
class GraphQLOperationTracker(
    private val sdkCoreReference: SdkReference,
    private val graphQLExtractor: GraphQLExtractor = GraphQLExtractor()
) {

    private val internalLogger: InternalLogger
        get() = (sdkCoreReference.get() as? FeatureSdkCore)?.internalLogger ?: InternalLogger.UNBOUND

    /**
     * Moves the GraphQL attributes from the request headers to a request tag, for [loadApolloData].
     * Must be called before the request is sent.
     *
     * @param requestInfo the request about to be sent
     * @return the request to send instead of [requestInfo], or [requestInfo] itself if it has no
     * GraphQL headers or can't be modified
     */
    fun saveApolloData(requestInfo: HttpRequestInfo): HttpRequestInfo {
        val attributes = graphQLExtractor.extractGraphQLAttributes(requestInfo)
        return when {
            attributes.isEmpty() -> requestInfo
            requestInfo is MutableHttpRequestInfo -> {
                val builder = requestInfo.newBuilder()
                requestInfo.headers.keys.filter { it.isGraphQLHeader() }.forEach { builder.removeHeader(it) }
                builder.addTag(GraphQLAttributes::class.java, GraphQLAttributes(attributes)).build()
            }
            else -> {
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.MAINTAINER,
                    { WARN_REQUEST_NOT_MUTABLE }
                )
                requestInfo
            }
        }
    }

    /**
     * Whether the response body can contain GraphQL errors to report.
     *
     * @param requestInfo the request returned by [saveApolloData]
     * @param contentType the content type of the response
     * @return true if the request is a GraphQL one, and the response is a JSON document
     */
    internal fun canHaveErrors(requestInfo: HttpRequestInfo, contentType: String?): Boolean =
        requestInfo.graphQLAttributes != null && graphQLExtractor.isSupportedContentType(contentType)

    /**
     * Collects the RUM resource attributes of a GraphQL request, including the errors found in the response body.
     * It reports nothing itself: the caller adds the result to the attributes of the RUM resource.
     *
     * @param requestInfo the request returned by [saveApolloData]
     * @param responseInfo the response to read the errors from
     * @return the GraphQL attributes, or an empty map if the request is not a GraphQL one
     */
    @WorkerThread
    fun loadApolloData(requestInfo: HttpRequestInfo, responseInfo: HttpResponseInfo): Map<String, Any?> {
        val attributes = requestInfo.graphQLAttributes ?: return emptyMap()
        val contentType = responseInfo.contentType
        val errors = if (canHaveErrors(requestInfo, contentType)) {
            graphQLExtractor.extractGraphQLErrors(contentType, responseInfo.peekBody()?.string(), internalLogger)
        } else {
            null
        }

        return if (errors == null) attributes else attributes + (RumAttributes.GRAPHQL_ERRORS to errors)
    }

    // Some network libraries, such as Cronet, keep the names as they were given, and compare them with their case
    private fun String.isGraphQLHeader(): Boolean =
        GraphQLHeaders.entries.any { equals(it.headerValue, ignoreCase = true) }

    private val HttpRequestInfo.graphQLAttributes: Map<String, Any?>?
        get() = tag(GraphQLAttributes::class.java)?.attributes

    internal data class GraphQLAttributes(
        val attributes: Map<String, Any?>
    ) {
        // Network libraries can print the tags of a request, and the application can log the result
        override fun toString(): String = "GraphQLAttributes(redacted)"
    }

    internal companion object {
        internal const val WARN_REQUEST_NOT_MUTABLE =
            "GraphQL request can't be modified: its internal headers are sent to the server, " +
                "and its RUM resource has no GraphQL data."
    }
}
