/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.sample.webview

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import com.datadog.android.sample.BuildConfig
import com.datadog.android.sample.R
import com.datadog.android.vendor.sample.LocalServer

internal enum class WebPage(@StringRes val labelResId: Int) {
    PLAYGROUND(R.string.webview_page_playground),
    SHOPIST(R.string.webview_page_shopist)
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
            WebPage.SHOPIST -> SHOPIST_URL
        }

    fun selectPage(page: WebPage) {
        selectedPage = page
        if (isResumed && page == WebPage.PLAYGROUND) {
            ensureLocalServerStarted()
        }
    }

    fun onResume() {
        isResumed = true
        if (selectedPage == WebPage.PLAYGROUND) {
            ensureLocalServerStarted()
        }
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
            WebPage.SHOPIST -> candidateUrl.startsWith(SHOPIST_URL)
        }
    }

    private fun ensureLocalServerStarted() {
        if (!isLocalServerRunning) {
            localServer.start(
                PLAYGROUND_BASE_URL +
                    "?client_token=${BuildConfig.DD_CLIENT_TOKEN}" +
                    "&application_id=${BuildConfig.DD_RUM_APPLICATION_ID}" +
                    "&site=${BROWSER_SITE}"
            )
            isLocalServerRunning = true
        }
    }

    private fun stopLocalServerIfRunning() {
        if (isLocalServerRunning) {
            localServer.stop()
            isLocalServerRunning = false
        }
    }

    private companion object {
        const val PLAYGROUND_BASE_URL = "https://datadoghq.dev/browser-sdk-test-playground/"

        // Use shopist.io without www: Shopist's RUM config keys on window.location.host
        // and sets profilingSampleRate: 100 specifically for "shopist.io".
        const val SHOPIST_URL = "https://shopist.io/"
    }
}
