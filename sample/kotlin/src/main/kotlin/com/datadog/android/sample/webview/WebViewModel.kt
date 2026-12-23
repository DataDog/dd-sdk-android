/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.sample.webview

import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import com.datadog.android.sample.BuildConfig
import com.datadog.android.sample.R
import com.datadog.android.vendor.sample.LocalServer

internal enum class WebPage(@StringRes val labelResId: Int) {
    PLAYGROUND(R.string.webview_page_playground),
    JS_PROFILING(R.string.webview_page_js_profiling)
}

internal class WebViewModel(
    val localServer: LocalServer
) : ViewModel() {

    var selectedPage: WebPage = WebPage.PLAYGROUND
        private set

    private var isResumed: Boolean = false
    private var isLocalServerRunning: Boolean = false

    val url: String
        get() = when (selectedPage) {
            WebPage.PLAYGROUND -> localServer.getUrl()
            WebPage.JS_PROFILING -> buildRumUrl(localServer.profilingUrl())
        }

    fun selectPage(page: WebPage) {
        selectedPage = page
        if (isResumed) {
            ensureLocalServerStarted()
        }
    }

    fun onResume() {
        isResumed = true
        ensureLocalServerStarted()
    }

    fun onPause() {
        isResumed = false
        stopLocalServerIfRunning()
    }

    override fun onCleared() {
        stopLocalServerIfRunning()
        super.onCleared()
    }

    fun isSelectedPageUrl(candidateUrl: String?): Boolean {
        if (candidateUrl == null) return false
        return when (selectedPage) {
            WebPage.PLAYGROUND ->
                candidateUrl == localServer.getUrl() || candidateUrl.startsWith(PLAYGROUND_BASE_URL)
            WebPage.JS_PROFILING -> {
                val profilingUrl = localServer.profilingUrl()
                candidateUrl == profilingUrl ||
                    candidateUrl.startsWith("$profilingUrl?") ||
                    candidateUrl.startsWith("$profilingUrl/")
            }
        }
    }

    private fun ensureLocalServerStarted() {
        if (!isLocalServerRunning) {
            localServer.start(buildRumUrl(PLAYGROUND_BASE_URL))
            isLocalServerRunning = true
        }
    }

    private fun stopLocalServerIfRunning() {
        if (isLocalServerRunning) {
            localServer.stop()
            isLocalServerRunning = false
        }
    }

    private fun buildRumUrl(baseUrl: String): String {
        return Uri.parse(baseUrl)
            .buildUpon()
            .appendQueryParameter(QUERY_CLIENT_TOKEN, BuildConfig.DD_CLIENT_TOKEN)
            .appendQueryParameter(QUERY_APPLICATION_ID, BuildConfig.DD_RUM_APPLICATION_ID)
            .appendQueryParameter(QUERY_SITE, BROWSER_SITE)
            .build()
            .toString()
    }

    private companion object {
        const val PLAYGROUND_BASE_URL = "https://datadoghq.dev/browser-sdk-test-playground/"
        const val QUERY_CLIENT_TOKEN = "client_token"
        const val QUERY_APPLICATION_ID = "application_id"
        const val QUERY_SITE = "site"
    }
}
