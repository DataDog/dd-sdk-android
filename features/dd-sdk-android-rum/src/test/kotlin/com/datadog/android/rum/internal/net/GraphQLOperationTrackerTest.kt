/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.instrumentation.network.HttpBodySnapshot
import com.datadog.android.api.instrumentation.network.HttpRequestInfo
import com.datadog.android.api.instrumentation.network.HttpResponseInfo
import com.datadog.android.api.instrumentation.network.PeekableBodyInfo
import com.datadog.android.api.instrumentation.network.tag
import com.datadog.android.core.SdkReference
import com.datadog.android.internal.network.GraphQLHeaders
import com.datadog.android.internal.network.HttpSpec
import com.datadog.android.internal.utils.toBase64
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.internal.net.GraphQLExtractor.Companion.JSON_CONTENT_TYPES
import com.datadog.android.rum.internal.net.GraphQLOperationTracker.GraphQLAttributes
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.tests.elmyr.anHttpRequestInfo
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONArray
import org.json.JSONException
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.Locale

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class GraphQLOperationTrackerTest {

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockSdkReference: SdkReference

    @Mock
    lateinit var mockGraphQLExtractor: GraphQLExtractor

    @Mock(extraInterfaces = [PeekableBodyInfo::class])
    lateinit var mockResponseInfo: HttpResponseInfo

    @StringForgery
    lateinit var fakeOperationName: String

    @StringForgery
    lateinit var fakeOperationType: String

    @StringForgery
    lateinit var fakeVariables: String

    @StringForgery
    lateinit var fakePayload: String

    @StringForgery(regex = "[a-z]{4,16}")
    lateinit var fakeErrorMessage: String

    private lateinit var fakeAttributes: Map<String, Any?>

    private lateinit var fakeContentType: String

    private lateinit var testedTracker: GraphQLOperationTracker

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeAttributes = mapOf(
            RumAttributes.GRAPHQL_OPERATION_NAME to fakeOperationName,
            RumAttributes.GRAPHQL_OPERATION_TYPE to fakeOperationType,
            RumAttributes.GRAPHQL_VARIABLES to fakeVariables,
            RumAttributes.GRAPHQL_PAYLOAD to fakePayload
        )
        fakeContentType = forge.anElementFrom(JSON_CONTENT_TYPES)
        whenever(mockResponseInfo.contentType) doReturn fakeContentType
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkReference.get()) doReturn mockSdkCore
        testedTracker = GraphQLOperationTracker(mockSdkReference)
    }

    // region saveApolloData

    @Test
    fun `M move GraphQL headers to a tag W saveApolloData() {GraphQL request}`(
        forge: Forge,
        @StringForgery(regex = "x-[a-z]{4,8}") fakeHeaderName: String,
        @StringForgery fakeHeaderValue: String
    ) {
        // Given
        val fakeRequestInfo = forge.aGraphQLRequestInfo(mapOf(fakeHeaderName to fakeHeaderValue))

        // When
        val result = testedTracker.saveApolloData(fakeRequestInfo)

        // Then
        assertThat(result.headers.keys).doesNotContainAnyElementsOf(GraphQLHeaders.entries.map { it.headerValue })
        assertThat(result.headers).containsEntry(fakeHeaderName, listOf(fakeHeaderValue))
        assertThat(result.url).isEqualTo(fakeRequestInfo.url)
        assertThat(result.method).isEqualTo(fakeRequestInfo.method)
        assertThat(result.tag(GraphQLAttributes::class.java)).isEqualTo(GraphQLAttributes(fakeAttributes))
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M save the extracted attributes W saveApolloData() {custom extractor}`(
        @Forgery fakeRequestInfo: HttpRequestInfo
    ) {
        // Given
        testedTracker = GraphQLOperationTracker(mockSdkReference, mockGraphQLExtractor)
        whenever(mockGraphQLExtractor.extractGraphQLAttributes(fakeRequestInfo)) doReturn fakeAttributes

        // When
        val result = testedTracker.saveApolloData(fakeRequestInfo)

        // Then
        assertThat(result.tag(GraphQLAttributes::class.java)).isEqualTo(GraphQLAttributes(fakeAttributes))
    }

    @Test
    fun `M not expose the GraphQL data W toString()`() {
        // When
        val result = GraphQLAttributes(fakeAttributes).toString()

        // Then
        assertThat(result).isEqualTo("GraphQLAttributes(redacted)")
    }

    @Test
    fun `M move GraphQL headers to a tag W saveApolloData() {header names in another case}`(forge: Forge) {
        // Given
        val fakeHeaders = forge.aGraphQLRequestInfo().headers
            .map { (name, values) -> name.uppercase(Locale.US) to values.first() }
            .toMap()

        // When
        val result = testedTracker.saveApolloData(forge.anHttpRequestInfo(fakeHeaders))

        // Then
        assertThat(result.headers.keys.map { it.lowercase(Locale.US) })
            .doesNotContainAnyElementsOf(GraphQLHeaders.entries.map { it.headerValue })
        assertThat(result.tag(GraphQLAttributes::class.java)).isEqualTo(GraphQLAttributes(fakeAttributes))
    }

    @Test
    fun `M move only the given attributes W saveApolloData() {one GraphQL header}`(forge: Forge) {
        // Given
        val (header, attribute) = forge.anElementFrom(
            GraphQLHeaders.DD_GRAPHQL_NAME_HEADER to RumAttributes.GRAPHQL_OPERATION_NAME,
            GraphQLHeaders.DD_GRAPHQL_TYPE_HEADER to RumAttributes.GRAPHQL_OPERATION_TYPE,
            GraphQLHeaders.DD_GRAPHQL_VARIABLES_HEADER to RumAttributes.GRAPHQL_VARIABLES,
            GraphQLHeaders.DD_GRAPHQL_PAYLOAD_HEADER to RumAttributes.GRAPHQL_PAYLOAD
        )
        val fakeRequestInfo = forge.anHttpRequestInfo(mapOf(header.headerValue to fakePayload.toBase64()))

        // When
        val result = testedTracker.saveApolloData(fakeRequestInfo)

        // Then
        assertThat(result.headers).doesNotContainKey(header.headerValue)
        assertThat(result.tag(GraphQLAttributes::class.java))
            .isEqualTo(GraphQLAttributes(mapOf(attribute to fakePayload)))
    }

    @Test
    fun `M return the same request W saveApolloData() {no GraphQL headers}`(
        @Forgery fakeRequestInfo: HttpRequestInfo
    ) {
        // When
        val result = testedTracker.saveApolloData(fakeRequestInfo)

        // Then
        assertThat(result).isSameAs(fakeRequestInfo)
        assertThat(result.tag(GraphQLAttributes::class.java)).isNull()
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M keep the tag W saveApolloData() twice {two instrumentations installed}`(forge: Forge) {
        // Given
        val preparedRequestInfo = testedTracker.saveApolloData(forge.aGraphQLRequestInfo())

        // When
        val result = GraphQLOperationTracker(mockSdkReference).saveApolloData(preparedRequestInfo)

        // Then
        assertThat(result.tag(GraphQLAttributes::class.java)).isEqualTo(GraphQLAttributes(fakeAttributes))
    }

    @Test
    fun `M return the same request and log W saveApolloData() {GraphQL request is not mutable}`(forge: Forge) {
        // Given
        val fakeRequestInfo = ImmutableRequestInfo(forge.aGraphQLRequestInfo())

        // When
        val result = testedTracker.saveApolloData(fakeRequestInfo)

        // Then
        assertThat(result).isSameAs(fakeRequestInfo)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            GraphQLOperationTracker.WARN_REQUEST_NOT_MUTABLE
        )
    }

    @Test
    fun `M log only the second request W saveApolloData() {SDK initialized after the first one}`(forge: Forge) {
        // Given
        val fakeRequestInfo = ImmutableRequestInfo(forge.aGraphQLRequestInfo())
        whenever(mockSdkReference.get()).doReturn(null, mockSdkCore)

        // When
        repeat(2) { testedTracker.saveApolloData(fakeRequestInfo) }

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            GraphQLOperationTracker.WARN_REQUEST_NOT_MUTABLE
        )
    }

    // endregion

    // region canHaveErrors

    @Test
    fun `M return true W canHaveErrors() {GraphQL request, JSON response}`(forge: Forge) {
        // When
        val result = testedTracker.canHaveErrors(forge.aPreparedRequestInfo(), fakeContentType)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M return false W canHaveErrors() {GraphQL request, other response}`(forge: Forge) {
        // Given
        val contentType = forge.aNullable { forge.aNotSupportedContentType() }

        // When
        val result = testedTracker.canHaveErrors(forge.aPreparedRequestInfo(), contentType)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return false W canHaveErrors() {regular request}`(@Forgery fakeRequestInfo: HttpRequestInfo) {
        // When
        val result = testedTracker.canHaveErrors(fakeRequestInfo, fakeContentType)

        // Then
        assertThat(result).isFalse()
    }

    // endregion

    // region loadApolloData

    @Test
    fun `M return the extracted errors W loadApolloData() {custom extractor}`(
        forge: Forge,
        @StringForgery fakeBody: String,
        @StringForgery fakeErrors: String
    ) {
        // Given
        val fakeRequestInfo = forge.aPreparedRequestInfo()
        testedTracker = GraphQLOperationTracker(mockSdkReference, mockGraphQLExtractor)
        stubBody(fakeBody)
        whenever(mockGraphQLExtractor.isSupportedContentType(fakeContentType)) doReturn true
        whenever(mockGraphQLExtractor.extractGraphQLErrors(fakeContentType, fakeBody, mockInternalLogger))
            .doReturn(fakeErrors)

        // When
        val result = testedTracker.loadApolloData(fakeRequestInfo, mockResponseInfo)

        // Then
        assertThat(result).isEqualTo(fakeAttributes + (RumAttributes.GRAPHQL_ERRORS to fakeErrors))
    }

    @Test
    fun `M return attributes and errors W loadApolloData() {response with errors}`(forge: Forge) {
        // Given
        stubBody("""{"data":null,"errors":[{"message":"$fakeErrorMessage"}]}""")

        // When
        val result = testedTracker.loadApolloData(forge.aPreparedRequestInfo(), mockResponseInfo)

        // Then
        assertThat(result - RumAttributes.GRAPHQL_ERRORS).isEqualTo(fakeAttributes)
        val errors = JSONArray(result[RumAttributes.GRAPHQL_ERRORS] as String)
        assertThat(errors.length()).isEqualTo(1)
        assertThat(errors.getJSONObject(0).getString("message")).isEqualTo(fakeErrorMessage)
    }

    @Test
    fun `M return attributes only W loadApolloData() {no errors, or body not available}`(forge: Forge) {
        // Given
        stubBody(forge.aNullable { """{"data":{"user":"$fakeErrorMessage"}}""" })

        // When
        val result = testedTracker.loadApolloData(forge.aPreparedRequestInfo(), mockResponseInfo)

        // Then
        assertThat(result).isEqualTo(fakeAttributes)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M return attributes only W loadApolloData() {library can't peek the body}`(
        forge: Forge,
        @Mock mockNotPeekableResponseInfo: HttpResponseInfo
    ) {
        // Given
        whenever(mockNotPeekableResponseInfo.contentType) doReturn fakeContentType

        // When
        val result = testedTracker.loadApolloData(forge.aPreparedRequestInfo(), mockNotPeekableResponseInfo)

        // Then
        assertThat(result).isEqualTo(fakeAttributes)
    }

    @Test
    fun `M return attributes only and log W loadApolloData() {malformed errors}`(forge: Forge) {
        // Given
        stubBody("""{"errors":[{"message":"$fakeErrorMessage""")

        // When
        val result = testedTracker.loadApolloData(forge.aPreparedRequestInfo(), mockResponseInfo)

        // Then
        assertThat(result).isEqualTo(fakeAttributes)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            GraphQLExtractor.ERROR_EXTRACT_GRAPHQL_ERRORS,
            throwableClass = JSONException::class.java
        )
    }

    @Test
    fun `M not read the body W loadApolloData() {not a JSON response}`(forge: Forge) {
        // Given
        whenever(mockResponseInfo.contentType) doReturn forge.aNullable { forge.aNotSupportedContentType() }

        // When
        val result = testedTracker.loadApolloData(forge.aPreparedRequestInfo(), mockResponseInfo)

        // Then
        assertThat(result).isEqualTo(fakeAttributes)
        verify(mockResponseInfo as PeekableBodyInfo, never()).peekBody(any())
    }

    @Test
    fun `M return empty map and not touch the response W loadApolloData() {regular request}`(
        @Forgery fakeRequestInfo: HttpRequestInfo
    ) {
        // When
        val result = testedTracker.loadApolloData(fakeRequestInfo, mockResponseInfo)

        // Then
        assertThat(result).isEmpty()
        verifyNoInteractions(mockResponseInfo)
    }

    // endregion

    private fun stubBody(body: String?) {
        whenever((mockResponseInfo as PeekableBodyInfo).peekBody(HttpBodySnapshot.DEFAULT_MAX_BODY_BYTES))
            .doReturn(body?.let { HttpBodySnapshot(it.toByteArray(), fakeContentType) })
    }

    private fun Forge.aGraphQLRequestInfo(otherHeaders: Map<String, String> = emptyMap()) = anHttpRequestInfo(
        otherHeaders + mapOf(
            GraphQLHeaders.DD_GRAPHQL_NAME_HEADER.headerValue to fakeOperationName.toBase64(),
            GraphQLHeaders.DD_GRAPHQL_TYPE_HEADER.headerValue to fakeOperationType.toBase64(),
            GraphQLHeaders.DD_GRAPHQL_VARIABLES_HEADER.headerValue to fakeVariables.toBase64(),
            GraphQLHeaders.DD_GRAPHQL_PAYLOAD_HEADER.headerValue to fakePayload.toBase64()
        )
    )

    private fun Forge.aPreparedRequestInfo() =
        testedTracker.saveApolloData(aGraphQLRequestInfo())

    private fun Forge.aNotSupportedContentType() =
        anElementFrom(HttpSpec.ContentType.values() - HttpSpec.ContentType.APPLICATION_JSON)

    private class ImmutableRequestInfo(delegate: HttpRequestInfo) : HttpRequestInfo by delegate
}
