/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.utils.forge

import com.datadog.android.webview.internal.profiling.WebViewProfileEvent
import com.google.gson.JsonObject
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.ForgeryFactory

internal class WebViewProfileEventForgeryFactory : ForgeryFactory<WebViewProfileEvent> {
    override fun getForgery(forge: Forge): WebViewProfileEvent {
        return WebViewProfileEvent(
            profile = forge.getForgery<JsonObject>(),
            trace = forge.getForgery<JsonObject>()
        )
    }
}
