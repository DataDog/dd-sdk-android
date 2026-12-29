/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.network.tests

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.apollographql.apollo.ApolloClient
import com.datadog.android.apollo.DatadogApolloInterceptor
import com.datadog.android.rum.model.ResourceEvent
import com.datadog.android.rum.utils.graphql.GraphQLScenario
import com.datadog.android.sdk.integration.network.graphql.CronetGraphQLClient
import com.datadog.android.sdk.integration.network.graphql.CronetHttpEngine
import com.datadog.android.sdk.integration.network.graphql.UserQuery
import com.datadog.android.sdk.integration.network.rules.GraphQLTestRule
import fr.xgouchet.elmyr.Forge
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.assertj.core.api.Assertions.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** The GraphQL cases which depend on how the application reads the response from Cronet. */
@RunWith(AndroidJUnit4::class)
internal class CronetGraphQLTest {

    @get:Rule
    val graphQLRule = GraphQLTestRule()

    private val forge = Forge()

    @Test
    fun mustReportErrors_whenResponseReadInSmallChunks() {
        verifyErrorsReported(newClient(bufferSize = forge.anInt(min = 1, max = 64)))
    }

    @Test
    fun mustReportErrors_whenBufferNotClearedBetweenReads() {
        // Given
        val fakeExchange = GraphQLScenario.SEVERAL_ERRORS.create(forge)
        val chunkSize = forge.anInt(min = 8, max = 32)
        graphQLRule.mockServer.enqueue(
            MockResponse()
                .setHeader("Content-Type", fakeExchange.contentType)
                .setChunkedBody(fakeExchange.responseBody, chunkSize)
                .throttleBody(CHUNKS_PER_PERIOD * chunkSize, THROTTLE_PERIOD_MS, TimeUnit.MILLISECONDS)
        )

        // When
        val receivedBody = newClient(isBufferReused = true).execute(graphQLRule.url, fakeExchange)

        // Then
        assertThat(receivedBody).isEqualTo(fakeExchange.responseBody)
        assertThat(graphQLRule.awaitSingleResource().graphql).isEqualTo(fakeExchange.expectedGraphQL)
    }

    @Test
    fun mustReportEachErrorOnItsResource_whenConcurrentRequestsToSameUrl() {
        // Given
        val fakeExchanges = List(CONCURRENT_REQUESTS) { GraphQLScenario.SEVERAL_ERRORS.create(forge) }
        fakeExchanges.forEach { graphQLRule.enqueue(it) }
        val client = newClient(bufferSize = SMALL_BUFFER_SIZE)

        // When
        val receivedBodies = fakeExchanges
            .map { client.start(graphQLRule.url, it.requestHeaders, it.requestBody.toByteArray()) }
            .map { it.get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS).body.decodeToString() }

        // Then
        // the server doesn't answer in the order of the calls, so the responses are matched by their body
        val errorsByOperation = fakeExchanges.zip(receivedBodies).associate { (sent, receivedBody) ->
            sent.expectedGraphQL?.operationName to
                fakeExchanges.single { it.responseBody == receivedBody }.expectedGraphQL?.errors
        }
        val reported = graphQLRule.awaitResources(count = CONCURRENT_REQUESTS)
            .associate { it.graphql?.operationName to it.graphql?.errors }
        assertThat(reported).isEqualTo(errorsByOperation)
    }

    @Test
    fun mustReportErrorWithoutGraphQLData_whenCancelledInTheMiddleOfResponse() {
        // Given
        val fakeExchange = GraphQLScenario.SEVERAL_ERRORS.create(forge)
        graphQLRule.enqueue(fakeExchange)

        // When
        assertThrows(ExecutionException::class.java) {
            newClient(bufferSize = 1, cancelAfterFirstRead = true).execute(graphQLRule.url, fakeExchange)
        }

        // Then
        verifyErrorWithoutGraphQLData()
    }

    @Test
    fun mustReportErrorWithoutGraphQLData_whenNetworkFailure() {
        // Given
        val fakeExchange = GraphQLScenario.OPERATION_WITH_PAYLOAD.create(forge)
        graphQLRule.mockServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))

        // When
        assertThrows(ExecutionException::class.java) { newClient().execute(graphQLRule.url, fakeExchange) }

        // Then
        verifyErrorWithoutGraphQLData()
    }

    @Test
    fun mustReportGraphQLData_whenApolloUsesCronet() {
        // Given
        val fakeId = forge.anAlphabeticalString()
        val fakeMessage = forge.anAlphabeticalString()
        graphQLRule.mockServer.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"data":{"user":null},"errors":[{"message":"$fakeMessage"}]}""")
        )
        val apolloClient = ApolloClient.Builder()
            .serverUrl(graphQLRule.url)
            .httpEngine(CronetHttpEngine(newClient()))
            .addInterceptor(DatadogApolloInterceptor(sendGraphQLPayloads = true))
            .build()

        // When
        runBlocking { apolloClient.query(UserQuery(fakeId)).execute() }

        // Then
        val graphQL = checkNotNull(graphQLRule.awaitSingleResource().graphql) { "Expected GraphQL data" }
        assertThat(graphQL.operationType).isEqualTo(ResourceEvent.OperationType.QUERY)
        assertThat(graphQL.operationName).isEqualTo(UserQuery.NAME)
        assertThat(graphQL.variables).contains(fakeId)
        assertThat(graphQL.payload).contains(UserQuery.DOCUMENT)
        assertThat(graphQL.errors).isEqualTo(listOf(ResourceEvent.Error(message = fakeMessage)))
        graphQLRule.assertNoGraphQLHeadersReceived()
    }

    // region Helpers

    private fun verifyErrorsReported(client: CronetGraphQLClient) {
        // Given
        val fakeExchange = GraphQLScenario.SEVERAL_ERRORS.create(forge)
        graphQLRule.enqueue(fakeExchange)

        // When
        val receivedBody = client.execute(graphQLRule.url, fakeExchange)

        // Then
        assertThat(receivedBody).isEqualTo(fakeExchange.responseBody)
        assertThat(graphQLRule.awaitSingleResource().graphql).isEqualTo(fakeExchange.expectedGraphQL)
    }

    private fun verifyErrorWithoutGraphQLData() {
        assertThat(graphQLRule.awaitSingleError().toJson().toString()).doesNotContain("\"graphql\"", "_dd.graphql")
        graphQLRule.assertNoResources()
        graphQLRule.assertNoGraphQLHeadersReceived()
    }

    private fun newClient(
        bufferSize: Int = CronetGraphQLClient.DEFAULT_BUFFER_SIZE,
        isBufferReused: Boolean = false,
        cancelAfterFirstRead: Boolean = false
    ) = CronetGraphQLClient(
        engine = graphQLRule.cronetEngine,
        executor = graphQLRule.executor,
        bufferSize = bufferSize,
        isBufferReused = isBufferReused,
        cancelAfterFirstRead = cancelAfterFirstRead
    )

    // endregion

    companion object {
        private const val CONCURRENT_REQUESTS = 3
        private const val SMALL_BUFFER_SIZE = 64
        private const val CHUNKS_PER_PERIOD = 2L
        private const val THROTTLE_PERIOD_MS = 5L
        private const val REQUEST_TIMEOUT_SECONDS = 30L
    }
}
