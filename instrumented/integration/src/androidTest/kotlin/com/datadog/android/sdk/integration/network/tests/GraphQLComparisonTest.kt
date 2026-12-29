/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.network.tests

import com.datadog.android.okhttp.DatadogInterceptor
import com.datadog.android.okhttp.configureDatadogInstrumentation
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.utils.graphql.GraphQLScenario
import com.datadog.android.sdk.integration.network.graphql.CronetGraphQLClient
import com.datadog.android.sdk.integration.network.graphql.GraphQLClient
import com.datadog.android.sdk.integration.network.graphql.OkHttpGraphQLClient
import com.datadog.android.sdk.integration.network.rules.GraphQLTestRule
import com.datadog.android.trace.ExperimentalTraceApi
import fr.xgouchet.elmyr.Forge
import okhttp3.OkHttpClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Checks that all the network instrumentations report the same GraphQL data for the same request. */
@OptIn(ExperimentalRumApi::class, ExperimentalTraceApi::class)
@RunWith(Parameterized::class)
internal class GraphQLComparisonTest(
    private val scenario: GraphQLScenario
) {

    @get:Rule
    val graphQLRule = GraphQLTestRule()

    @Test
    fun mustReportTheExpectedGraphQLData_onAllClients() {
        val fakeExchange = scenario.create(Forge())

        createClients().forEach { (name, client) ->
            // Given
            graphQLRule.enqueue(fakeExchange)

            // When
            val receivedBody = client.execute(graphQLRule.url, fakeExchange)

            // Then
            assertThat(receivedBody).describedAs(name).isEqualTo(fakeExchange.responseBody)
            assertThat(graphQLRule.awaitSingleResource().graphql)
                .describedAs(name)
                .isEqualTo(fakeExchange.expectedGraphQL)
        }
        graphQLRule.assertNoGraphQLHeadersReceived()
    }

    private fun createClients(): Map<String, GraphQLClient> = mapOf(
        "DatadogInterceptor" to OkHttpGraphQLClient(
            OkHttpClient.Builder()
                .addInterceptor(
                    DatadogInterceptor.Builder(graphQLRule.tracedHosts).setTraceSampleRate(ALL_TRACES).build()
                )
                .build()
        ),
        "InstrumentedOkHttp" to OkHttpGraphQLClient(
            OkHttpClient.Builder()
                .configureDatadogInstrumentation(
                    rumInstrumentationConfiguration = graphQLRule.newRumConfiguration(),
                    apmInstrumentationConfiguration = graphQLRule.newApmConfiguration()
                )
                .build()
        ),
        "Cronet" to CronetGraphQLClient(graphQLRule.cronetEngine, graphQLRule.executor)
    )

    companion object {
        private const val ALL_TRACES = 100f

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun scenarios(): List<GraphQLScenario> = GraphQLScenario.entries
    }
}
