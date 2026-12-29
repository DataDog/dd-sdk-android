/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.okhttp.internal

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.instrumentation.network.HttpBodySnapshot
import com.datadog.android.api.instrumentation.network.HttpCacheDelivery
import com.datadog.android.api.instrumentation.network.HttpCacheInfo
import com.datadog.android.api.instrumentation.network.HttpRequestInfo
import com.datadog.android.api.instrumentation.network.HttpResponseInfo
import com.datadog.android.api.instrumentation.network.PeekableBodyInfo
import com.datadog.android.internal.network.HttpSpec
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException

internal class OkHttpResponseInfo(
    internal val originalResponse: Response,
    internal val internalLogger: InternalLogger
) : HttpResponseInfo, PeekableBodyInfo, HttpCacheInfo {

    override val contentType: String?
        get() = originalResponse.body?.contentType()?.mimeType()

    override val statusCode: Int get() = originalResponse.code

    override val url: String get() = originalResponse.request.url.toString()

    override val headers: Map<String, List<String>> get() = originalResponse.headers.toMultimap()

    @get:WorkerThread
    override val contentLength: Long?
        get() = try {
            if (HttpSpec.ContentType.isStream(contentType)) {
                null
            } else {
                // if there is a Content-Length available, we can read it directly
                // however, OkHttp will drop Content-Length header if transparent compression is
                // used (since the value reported cannot be applied to decompressed body), so to be
                // able to still read it, we force decompression by calling peekBody - unless this
                // is binary media (image/video/audio/octet-stream), which is large and not worth
                // buffering
                originalResponse.body?.contentLengthOrNull() ?: if (HttpSpec.ContentType.isBinaryMedia(contentType)) {
                    null
                } else {
                    originalResponse.peekBody(MAX_BODY_PEEK_BYTES).contentLengthOrNull()
                }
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

    override val request: HttpRequestInfo get() = OkHttpRequestInfo(originalResponse.request, internalLogger)

    // Only meaningful for an application interceptor: OkHttp runs its cache before network
    // interceptors, which get neither a cacheResponse nor a networkResponse and so always resolve
    // to Unknown. configureDatadogInstrumentation always registers the RUM adapter as an
    // application interceptor; DatadogInterceptor is documented to be added with addInterceptor.
    // OkHttp exposes no count of the bytes received for the headers, so network bytes are never
    // measured.
    //
    // Known limitation: neither Response nor EventListener gives the size of a 304 validation
    // exchange, so an accurate value isn't available. A validated hit is reported with the
    // placeholder transfer size of createCacheDeliveryAttributes (300 bytes, the value browsers
    // report for a validated hit, for consistency with Browser RUM data) instead of the real
    // header bytes that iOS and Cronet report. The cache status is the same, since the backend
    // only checks that the transfer size is positive; Headers.byteCount() would only be an
    // estimate (HPACK, framing), not a measured value.
    override val cacheDelivery: HttpCacheDelivery
        get() {
            val networkResponse = originalResponse.networkResponse
            return when {
                originalResponse.cacheResponse == null -> if (networkResponse == null) {
                    HttpCacheDelivery.Unknown
                } else {
                    HttpCacheDelivery.NetworkLoad(networkBytes = null)
                }
                // the payload comes from the final hop only: a redirect that went over the network
                // before it doesn't validate the cached entry, so this is still a local cache hit
                networkResponse == null -> HttpCacheDelivery.LocalHit
                networkResponse.code == HttpSpec.StatusCode.NOT_MODIFIED -> HttpCacheDelivery.ValidatedHit(
                    networkBytes = null
                )
                // the cached entry was stale, and the server sent a new one
                else -> HttpCacheDelivery.NetworkLoad(networkBytes = null)
            }
        }

    @WorkerThread
    @Suppress("ReturnCount")
    override fun peekBody(maxBytes: Long): HttpBodySnapshot? {
        if (maxBytes <= 0) return null
        val body = originalResponse.body ?: return null

        val limit = maxBytes.coerceAtMost(HttpBodySnapshot.DEFAULT_MAX_BODY_BYTES)

        return try {
            // contentType() is open, so a custom ResponseBody can throw from it, as can reading the
            // payload itself. Everything that touches the body stays inside this try.
            val mediaType = body.contentType()
            val bodyContentType = mediaType?.toString()
            val mimeType = mediaType?.mimeType()

            // A stream only ends when the peer closes it, so reading one here would block for as
            // long as it stays open, and the payload it carries is unbounded.
            if (originalResponse.isStreaming(mimeType)) return null

            // one byte over the limit, so that a payload landing exactly on it isn't flagged as
            // truncated, and anything bigger reliably is
            @Suppress("UnsafeThirdPartyFunctionCall") // exceptions are caught below
            val peeked = originalResponse.peekBody(limit + 1)

            @Suppress("UnsafeThirdPartyFunctionCall") // exceptions are caught below
            val available = peeked.contentLength().coerceAtLeast(0L)
            val isTruncated = available > limit

            // read exactly what is kept, rather than reading limit + 1 bytes and copying the
            // wanted prefix back out of them
            @Suppress("UnsafeThirdPartyFunctionCall") // exceptions are caught below
            val bytes = peeked.source().readByteArray(available.coerceAtMost(limit))

            HttpBodySnapshot(
                bytes = bytes,
                contentType = bodyContentType,
                isTruncated = isTruncated
            )
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // Custom response bodies may throw from any open method. A failed peek should be
            // visible to maintainers but must never break the application's response handling.
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { ERROR_PEEK_BODY },
                e
            )
            null
        }
    }

    internal companion object {

        // We need to limit this value as the body will be loaded in memory
        private const val MAX_BODY_PEEK_BYTES: Long = 512L * 1024L

        internal const val ERROR_PEEK_BODY = "Unable to peek response body."

        private fun ResponseBody.contentLengthOrNull(): Long? = contentLength().takeIf { it >= 0L }
    }
}
