/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.flagsperf

import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.api.storage.datastore.DataStoreWriteCallback
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.internal.persistence.Deserializer
import com.datadog.android.core.persistence.Serializer
import com.datadog.android.core.persistence.datastore.DataStoreContent
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * Wraps the real SDK core to observe the Flags network calls and the Flags data store.
 * It adds an OkHttp event listener and network interceptor, and it times data store reads and writes.
 * It does not change what the SDK sends or stores.
 */
internal class TimingSdkCore(private val delegate: InternalSdkCore) : InternalSdkCore by delegate {

    @Volatile
    private var flagsScope: FeatureScope? = null

    override fun getFeature(featureName: String): FeatureScope? {
        val scope = delegate.getFeature(featureName) ?: return null
        if (featureName != Feature.FLAGS_FEATURE_NAME) return scope
        return flagsScope ?: synchronized(this) {
            flagsScope ?: TimingFeatureScope(scope).also { flagsScope = it }
        }
    }

    override fun createOkHttpCallFactory(block: OkHttpClient.Builder.() -> Unit): Call.Factory {
        return delegate.createOkHttpCallFactory {
            block()
            eventListener(PrecomputeEventListener)
            addNetworkInterceptor(HeaderCaptureInterceptor)
        }
    }

    private class TimingFeatureScope(scope: FeatureScope) : FeatureScope by scope {
        override val dataStore: DataStoreHandler = TimingDataStore(scope.dataStore)
    }

    private class TimingDataStore(private val delegate: DataStoreHandler) : DataStoreHandler by delegate {

        override fun <T : Any> setValue(
            key: String,
            data: T,
            version: Int,
            callback: DataStoreWriteCallback?,
            serializer: Serializer<T>
        ) {
            Marks.mark("cache_write_start:$key")
            delegate.setValue(
                key,
                data,
                version,
                object : DataStoreWriteCallback {
                    override fun onSuccess() {
                        Marks.mark("cache_written:$key")
                        callback?.onSuccess()
                    }

                    override fun onFailure() {
                        Marks.mark("cache_write_failed:$key")
                        callback?.onFailure()
                    }
                },
                serializer
            )
        }

        override fun <T : Any> value(
            key: String,
            version: Int?,
            callback: DataStoreReadCallback<T>,
            deserializer: Deserializer<String, T>
        ) {
            Marks.mark("cache_read_start:$key")
            delegate.value(
                key,
                version,
                object : DataStoreReadCallback<T> {
                    override fun onSuccess(dataStoreContent: DataStoreContent<T>?) {
                        Marks.mark(if (dataStoreContent == null) "cache_read_empty:$key" else "cache_read_done:$key")
                        callback.onSuccess(dataStoreContent)
                    }

                    override fun onFailure() {
                        Marks.mark("cache_read_failed:$key")
                        callback.onFailure()
                    }
                },
                deserializer
            )
        }
    }

    private object PrecomputeEventListener : EventListener() {
        override fun callStart(call: Call) = mark("net_call_start")
        override fun dnsStart(call: Call, domainName: String) = mark("net_dns_start")
        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) = mark("net_dns_end")
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) =
            mark("net_connect_start")
        override fun secureConnectStart(call: Call) = mark("net_tls_start")
        override fun secureConnectEnd(call: Call, handshake: okhttp3.Handshake?) = mark("net_tls_end")
        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: okhttp3.Protocol?) {
            mark("net_connect_end")
            Marks.put("remote_address", inetSocketAddress.address.hostAddress ?: "?")
        }
        override fun connectFailed(
            call: Call,
            inetSocketAddress: InetSocketAddress,
            proxy: Proxy,
            protocol: okhttp3.Protocol?,
            ioe: IOException
        ) {
            mark("net_connect_failed")
            Marks.put("connect_failed_address", inetSocketAddress.address.hostAddress ?: "?")
        }
        override fun requestHeadersEnd(call: Call, request: okhttp3.Request) = mark("net_request_headers_sent")
        override fun requestBodyEnd(call: Call, byteCount: Long) {
            mark("net_request_sent")
            Marks.put("request_body_bytes", byteCount)
        }
        override fun responseHeadersStart(call: Call) = mark("net_response_first_byte")
        override fun responseHeadersEnd(call: Call, response: Response) {
            mark("net_response_headers")
            Marks.put("http_status", response.code)
        }
        override fun responseBodyEnd(call: Call, byteCount: Long) {
            mark("net_response_received")
            Marks.put("response_body_bytes_decoded", byteCount)
        }
        override fun callEnd(call: Call) = mark("net_call_end")
        override fun callFailed(call: Call, ioe: IOException) {
            mark("net_call_failed")
            Marks.put("net_error", ioe.javaClass.simpleName)
        }

        private fun mark(name: String) = Marks.mark(name)
    }

    private object HeaderCaptureInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val response = chain.proceed(chain.request())
            CACHE_HEADERS.forEach { name ->
                response.header(name)?.let { Marks.put("resp_header:$name", it) }
            }
            Marks.put("protocol", response.protocol.toString())
            return response
        }
    }

    companion object {
        // Response headers only. The request headers carry the client token and are never recorded.
        private val CACHE_HEADERS = listOf(
            "x-cache", "x-cache-hits", "cf-cache-status", "age", "x-served-by", "via",
            "cache-control", "content-length", "content-encoding", "server", "x-timer", "date"
        )
    }
}
