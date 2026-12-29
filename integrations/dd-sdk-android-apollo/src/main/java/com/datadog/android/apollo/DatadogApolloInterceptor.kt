/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.apollo

import com.apollographql.apollo.api.ApolloRequest
import com.apollographql.apollo.api.ApolloResponse
import com.apollographql.apollo.api.CustomScalarAdapters
import com.apollographql.apollo.api.Mutation
import com.apollographql.apollo.api.Operation
import com.apollographql.apollo.api.Query
import com.apollographql.apollo.api.Subscription
import com.apollographql.apollo.api.composeJsonRequest
import com.apollographql.apollo.api.json.buildJsonString
import com.apollographql.apollo.interceptor.ApolloInterceptor
import com.apollographql.apollo.interceptor.ApolloInterceptorChain
import com.datadog.android.apollo.internal.DefaultVariablesExtractor
import com.datadog.android.apollo.internal.VariablesExtractor
import com.datadog.android.internal.network.GraphQLHeaders
import com.datadog.android.internal.utils.toBase64
import kotlinx.coroutines.flow.Flow
import okio.IOException

/**
 * A Datadog Apollo interceptor for GraphQL operations.
 * @param sendGraphQLPayloads Should GraphQL payloads be reported or not. This is disabled by default.
 */
class DatadogApolloInterceptor(
    private val sendGraphQLPayloads: Boolean = false
) : ApolloInterceptor {

    private var variablesExtractor: VariablesExtractor = DefaultVariablesExtractor()

    /**
     * Internal constructor for testing purposes.
     * @param sendGraphQLPayloads should graphQL payloads be reported. This is disabled by default.
     * @param variablesExtractor custom variables extractor for testing
     */
    internal constructor(
        sendGraphQLPayloads: Boolean = false,
        variablesExtractor: VariablesExtractor
    ) : this(sendGraphQLPayloads) {
        this.variablesExtractor = variablesExtractor
    }

    override fun <D : Operation.Data> intercept(
        request: ApolloRequest<D>,
        chain: ApolloInterceptorChain
    ): Flow<ApolloResponse<D>> {
        val adapters = request.executionContext[CustomScalarAdapters.Key] ?: CustomScalarAdapters.Empty
        val operation = request.operation

        val operationName = operation.name().toBase64()
        val operationType = extractType(operation)?.toBase64()
        val operationVariables = variablesExtractor.extractVariables(operation, adapters)?.toBase64()

        val requestBuilder = request.newBuilder()
        requestBuilder
            .addHttpHeader(GraphQLHeaders.DD_GRAPHQL_NAME_HEADER.headerValue, operationName)

        operationType?.let {
            requestBuilder.addHttpHeader(GraphQLHeaders.DD_GRAPHQL_TYPE_HEADER.headerValue, operationType)
        }

        operationVariables?.let {
            requestBuilder.addHttpHeader(GraphQLHeaders.DD_GRAPHQL_VARIABLES_HEADER.headerValue, operationVariables)
        }

        if (sendGraphQLPayloads) {
            extractPayload(operation, adapters)?.toBase64()?.let {
                requestBuilder.addHttpHeader(GraphQLHeaders.DD_GRAPHQL_PAYLOAD_HEADER.headerValue, it)
            }
        }

        val newRequest = requestBuilder.build()

        return chain.proceed(newRequest)
    }

    private fun <D : Operation.Data> extractType(operation: Operation<D>): String? =
        when (operation) {
            is Query<*> -> "query"
            is Mutation<*> -> "mutation"
            // subscriptions not currently tracked
            is Subscription<*> -> "subscription"
            else -> null // custom Operation implementation
        }

    private fun <D : Operation.Data> extractPayload(
        operation: Operation<D>,
        adapters: CustomScalarAdapters
    ): String? =
        try {
            buildJsonString {
                operation.composeJsonRequest(this, adapters)
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalStateException) {
            // Apollo-generated operations throw it when document generation is disabled
            null
        } catch (@Suppress("TooGenericExceptionCaught") _: NullPointerException) {
            // document() can return null despite its non-null Kotlin signature
            null
        }
}
