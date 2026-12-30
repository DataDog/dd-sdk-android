/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.network.graphql

import com.datadog.android.internal.network.HttpSpec
import com.datadog.android.rum.utils.graphql.GraphQLExchange
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.chromium.net.CronetEngine
import org.chromium.net.CronetException
import org.chromium.net.UploadDataProvider
import org.chromium.net.UploadDataSink
import org.chromium.net.UrlRequest
import org.chromium.net.UrlResponseInfo
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Sends the request of a [GraphQLExchange], and returns the response body received by the application. */
internal interface GraphQLClient {

    fun execute(url: String, exchange: GraphQLExchange): String
}

internal class OkHttpGraphQLClient(private val okHttpClient: OkHttpClient) : GraphQLClient {

    override fun execute(url: String, exchange: GraphQLExchange): String {
        val request = Request.Builder()
            .url(url)
            .apply { exchange.requestHeaders.forEach { (name, value) -> header(name, value) } }
            .post(exchange.requestBody.toRequestBody(HttpSpec.ContentType.APPLICATION_JSON.toMediaType()))
            .build()
        return okHttpClient.newCall(request).execute().use { it.body?.string().orEmpty() }
    }
}

/**
 * @param bufferSize the size of the buffer given to Cronet
 * @param isBufferReused whether the application lets Cronet fill the buffer completely before clearing
 * it, instead of clearing it before each read
 * @param cancelAfterFirstRead whether the application cancels the request in the middle of the response
 */
internal class CronetGraphQLClient(
    private val engine: CronetEngine,
    private val executor: Executor,
    private val bufferSize: Int = DEFAULT_BUFFER_SIZE,
    private val isBufferReused: Boolean = false,
    private val cancelAfterFirstRead: Boolean = false
) : GraphQLClient {

    override fun execute(url: String, exchange: GraphQLExchange): String = start(
        url = url,
        headers = exchange.requestHeaders,
        body = exchange.requestBody.toByteArray()
    ).get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS).body.decodeToString()

    fun start(url: String, headers: Map<String, String>, body: ByteArray): Future<CronetResponse> {
        val result = ResponseFuture()
        engine.newUrlRequestBuilder(url, BodyReader(result), executor)
            .setHttpMethod(HttpSpec.Method.POST)
            .apply { headers.forEach { (name, value) -> addHeader(name, value) } }
            .addHeader(HttpSpec.Header.CONTENT_TYPE, HttpSpec.ContentType.APPLICATION_JSON)
            .setUploadDataProvider(ByteArrayUploadDataProvider(body), executor)
            .build()
            .start()
        return result
    }

    private inner class BodyReader(private val result: ResponseFuture) : UrlRequest.Callback() {
        private val body = ByteArrayOutputStream()
        private var consumedPosition = 0

        override fun onRedirectReceived(request: UrlRequest, info: UrlResponseInfo, newLocationUrl: String) {
            request.followRedirect()
        }

        override fun onResponseStarted(request: UrlRequest, info: UrlResponseInfo) {
            request.read(ByteBuffer.allocateDirect(bufferSize))
        }

        override fun onReadCompleted(request: UrlRequest, info: UrlResponseInfo, byteBuffer: ByteBuffer) {
            val unread = byteBuffer.duplicate()
            unread.flip()
            unread.position(consumedPosition)
            val bytes = ByteArray(unread.remaining()).also { unread.get(it) }
            body.write(bytes, 0, bytes.size)
            if (isBufferReused && byteBuffer.hasRemaining()) {
                consumedPosition = byteBuffer.position()
            } else {
                consumedPosition = 0
                byteBuffer.clear()
            }
            if (cancelAfterFirstRead) request.cancel() else request.read(byteBuffer)
        }

        override fun onSucceeded(request: UrlRequest, info: UrlResponseInfo) {
            result.set(CronetResponse(info, body.toByteArray()))
        }

        override fun onFailed(request: UrlRequest, info: UrlResponseInfo?, error: CronetException) {
            result.setException(error)
        }

        override fun onCanceled(request: UrlRequest, info: UrlResponseInfo?) {
            result.setException(IOException("Request cancelled"))
        }
    }

    // CompletableFuture requires API 24
    private class ResponseFuture : FutureTask<CronetResponse>({ error("Completed by the request callback") }) {
        public override fun set(response: CronetResponse) = super.set(response)
        public override fun setException(error: Throwable) = super.setException(error)
    }

    private class ByteArrayUploadDataProvider(private val bytes: ByteArray) : UploadDataProvider() {
        private var offset = 0

        override fun getLength(): Long = bytes.size.toLong()

        override fun read(uploadDataSink: UploadDataSink, byteBuffer: ByteBuffer) {
            val count = minOf(bytes.size - offset, byteBuffer.remaining())
            byteBuffer.put(bytes, offset, count)
            offset += count
            uploadDataSink.onReadSucceeded(false)
        }

        override fun rewind(uploadDataSink: UploadDataSink) {
            offset = 0
            uploadDataSink.onRewindSucceeded()
        }
    }

    companion object {
        const val DEFAULT_BUFFER_SIZE = 32 * 1024
        private const val REQUEST_TIMEOUT_SECONDS = 30L
    }
}

internal class CronetResponse(val info: UrlResponseInfo, val body: ByteArray)
