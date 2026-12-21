/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.sample.webview

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
    private lateinit var webView: WebView
    private lateinit var pageTabs: TabLayout
    private var loadedPage: WebPage? = null

    private val webViewTrackingHosts = listOf(
        "datadoghq.dev"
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
        webView = rootView.findViewById(R.id.webview)
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                GlobalRumMonitor.get().addViewLoadingTime(overwrite = false)
            }
        }
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        WebViewTracking.enable(webView, webViewTrackingHosts)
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
        loadSelectedPageIfNeeded()
    }

    override fun onPause() {
        super.onPause()
        viewModel.onPause()
    }

    override fun onDestroyView() {
        loadedPage = null
        super.onDestroyView()
    }

    // endregion

    private fun setupPageTabs() {
        WebPage.entries.forEach { page ->
            val tab = pageTabs.newTab()
                .setText(page.labelResId)
                .setTag(page)
            pageTabs.addTab(tab, page == viewModel.selectedPage)
        }
        pageTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                val page = tab?.tag as? WebPage ?: return
                viewModel.selectPage(page)
                loadSelectedPageIfNeeded()
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) = Unit

            override fun onTabReselected(tab: TabLayout.Tab?) = Unit
        })
    }

    private fun loadSelectedPageIfNeeded() {
        val targetPage = viewModel.selectedPage
        if (loadedPage != targetPage) {
            loadedPage = targetPage
            webView.loadUrl(viewModel.url)
        }
    }

    companion object {
        fun newInstance(): WebFragment {
            return WebFragment()
        }
    }
}
