/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.sample.flags

import android.content.Context
import com.datadog.android.flags.Flags
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.openfeature.asOpenFeatureProvider
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.sample.Preferences
import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.Value
import dev.openfeature.kotlin.sdk.events.OpenFeatureProviderEvents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.UUID

/**
 * Enables Flags, sets the Datadog OpenFeature provider and its evaluation context, and reports provider errors to RUM.
 * @param context the application context
 * @param scope the scope that observes the OpenFeature provider events
 */
internal fun initializeFlags(context: Context, scope: CoroutineScope) {
    // Enable Datadog Flags feature
    val flagsConfig = FlagsConfiguration.Builder().build()
    Flags.enable(flagsConfig)

    // Create FlagsClient and convert to OpenFeature provider
    val flagsClient = FlagsClient.Builder().build()
    // Application-lifetime callback; lifecycle-scoped callers retain the subscription and call unsubscribe().
    flagsClient.onFirstFlags { event ->
        logAndEvaluateFirstFlags(flagsClient, event) { message -> Timber.i(message) }
    }
    val provider = flagsClient.asOpenFeatureProvider()

    // Set as OpenFeature provider
    OpenFeatureAPI.setProvider(provider)

    // Set evaluation context on OpenFeatureAPI (provider forwards to FlagsClient)
    val preferences = Preferences.defaultPreferences(context)
    val userId = preferences.getUserId()?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
    val attributes = buildMap {
        put("userId", Value.String(userId))
        preferences.getUserName()?.takeIf { it.isNotBlank() }?.let {
            put("userName", Value.String(it))
        }
        preferences.getUserEmail()?.takeIf { it.isNotBlank() }?.let {
            put("userEmail", Value.String(it))
        }
    }

    // Setting a blank targeting key results in all users being assigned the same bucket where randomization occurs.
    val evaluationContext = ImmutableContext(
        targetingKey = userId,
        attributes = attributes
    )
    OpenFeatureAPI.setEvaluationContext(evaluationContext)

    // Observe OpenFeature provider state changes
    scope.launch {
        provider.observe()
            .catch { error ->
                GlobalRumMonitor.get().addError(
                    "OpenFeature observer error",
                    RumErrorSource.SOURCE,
                    error,
                    mapOf("component" to "openfeature-observer")
                )
            }
            .collect { event ->
                if (event is OpenFeatureProviderEvents.ProviderError) {
                    GlobalRumMonitor.get().addError(
                        "OpenFeature provider error",
                        RumErrorSource.SOURCE,
                        event.error,
                        mapOf("component" to "openfeature-provider")
                    )
                }
            }
    }
}
