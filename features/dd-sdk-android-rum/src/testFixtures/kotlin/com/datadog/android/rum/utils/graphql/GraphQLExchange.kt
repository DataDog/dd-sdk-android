/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.utils.graphql

import com.datadog.android.rum.model.ResourceEvent

/**
 * A GraphQL request with its response, and what must be reported on its RUM resource. It doesn't
 * depend on the network library or on the test server.
 *
 * @property requestHeaders the headers set by the `DatadogApolloInterceptor`
 * @property requestBody the JSON body of the POST request
 * @property statusCode the status code of the response
 * @property contentType the `Content-Type` header of the response
 * @property responseBody the body the application must receive
 * @property isGzipped whether the server must compress [responseBody]
 * @property expectedGraphQL the `resource.graphql` block of the RUM resource, null if there is none
 */
data class GraphQLExchange(
    val requestHeaders: Map<String, String>,
    val requestBody: String,
    val statusCode: Int,
    val contentType: String,
    val responseBody: String,
    val isGzipped: Boolean,
    val expectedGraphQL: ResourceEvent.Graphql?
)
