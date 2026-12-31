/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.sample.webview

import android.annotation.SuppressLint
import android.net.http.SslError
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.sample.BuildConfig
import com.datadog.android.sample.R
import com.datadog.android.sample.SampleApplication
import com.datadog.android.webview.WebViewTracking
import com.google.android.material.tabs.TabLayout

internal class WebFragment : Fragment() {

    private lateinit var viewModel: WebViewModel
    private var webView: WebView? = null
    private var pageTabs: TabLayout? = null
    private var tabSelectedListener: TabLayout.OnTabSelectedListener? = null
    private var loadedPage: WebPage? = null

    private val webViewTrackingHosts = listOf(
        "datadoghq.dev",
        "127.0.0.1"
    )

    // region Fragment Lifecycle

    @OptIn(ExperimentalRumApi::class)
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val rootView = inflater.inflate(R.layout.fragment_web, container, false)
        pageTabs = rootView.findViewById(R.id.webview_page_tabs)
        val currentWebView = rootView.findViewById<WebView>(R.id.webview)
        webView = currentWebView
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        currentWebView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                GlobalRumMonitor.get().addViewLoadingTime(overwrite = false)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    loadedPage = null
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true) {
                    loadedPage = null
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                super.onReceivedSslError(view, handler, error)
                val failedUrl = error?.url
                if (failedUrl == view?.url || viewModel.isSelectedPageUrl(failedUrl)) {
                    loadedPage = null
                }
            }
        }
        currentWebView.settings.javaScriptEnabled = true
        currentWebView.settings.domStorageEnabled = true
        WebViewTracking.enable(currentWebView, webViewTrackingHosts)
        return rootView
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val factory = SampleApplication.getViewModelFactory(requireContext())
        viewModel = ViewModelProvider(this, factory)[WebViewModel::class.java]
        setupPageTabs()
    }

    override fun onResume() {
        super.onResume()
        viewModel.onResume()
        loadSelectedPage()
    }

    override fun onPause() {
        super.onPause()
        viewModel.onPause()
    }

    override fun onDestroyView() {
        tabSelectedListener?.let { listener ->
            pageTabs?.removeOnTabSelectedListener(listener)
        }
        tabSelectedListener = null
        pageTabs = null
        webView?.let { currentWebView ->
            currentWebView.stopLoading()
            (currentWebView.parent as? ViewGroup)?.removeView(currentWebView)
            currentWebView.destroy()
        }
        webView = null
        loadedPage = null
        super.onDestroyView()
    }

    // endregion

    private fun setupPageTabs() {
        val tabs = pageTabs ?: return
        WebPage.entries.forEach { page ->
            val tab = tabs.newTab()
                .setText(page.labelResId)
                .setTag(page)
            tabs.addTab(tab, page == viewModel.selectedPage)
        }
        val listener = object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                val page = tab?.tag as? WebPage ?: return
                viewModel.selectPage(page)
                loadSelectedPage()
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) = Unit

            override fun onTabReselected(tab: TabLayout.Tab?) {
                val page = tab?.tag as? WebPage ?: return
                viewModel.selectPage(page)
                loadSelectedPage(forceReload = true)
            }
        }
        tabSelectedListener = listener
        tabs.addOnTabSelectedListener(listener)
    }

    private fun loadSelectedPage(forceReload: Boolean = false) {
        val targetPage = viewModel.selectedPage
        if (forceReload || loadedPage != targetPage) {
            loadedPage = targetPage
            webView?.loadUrl(viewModel.url)
        }
    }

    companion object {
        fun newInstance(): WebFragment {
            return WebFragment()
        }
    }
}
