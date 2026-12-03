/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import android.content.SharedPreferences
import com.datadog.android.api.InternalLogger

/**
 * Creates every response signing object that the feature and the client need.
 *
 * Only [com.datadog.android.flags.FlagsConfiguration.Builder.experimentalResponseSigning] references
 * [ResponseSigningComponents], the only implementation. In an app that never calls it, R8 finds no instance of this
 * type, so it removes the whole signing stack, the v1 verifier included.
 */
internal interface ResponseSigningFactory {
    fun context(): ResponseSigningContext

    fun minimumNotBeforeStore(preferences: SharedPreferences): MinimumNotBeforeStore

    @Suppress("LongParameterList") // The state needs the client's clocks, logger and identity.
    fun state(
        configuration: ResponseSigningConfiguration,
        environment: ResponseSigningEnvironment,
        logger: InternalLogger,
        context: ResponseSigningContext,
        minimumNotBefore: MinimumNotBeforeStore,
        intakeEndpoint: String?,
        sdkVersion: String,
        elapsedRealtimeMillis: () -> Long,
        nowSeconds: () -> Long
    ): ResponseSigningState
}

/** The production [ResponseSigningFactory]. */
internal object ResponseSigningComponents : ResponseSigningFactory {
    override fun context(): ResponseSigningContext = ResponseSigningContext()

    override fun minimumNotBeforeStore(preferences: SharedPreferences): MinimumNotBeforeStore =
        SharedPreferencesMinimumNotBeforeStore(preferences)

    override fun state(
        configuration: ResponseSigningConfiguration,
        environment: ResponseSigningEnvironment,
        logger: InternalLogger,
        context: ResponseSigningContext,
        minimumNotBefore: MinimumNotBeforeStore,
        intakeEndpoint: String?,
        sdkVersion: String,
        elapsedRealtimeMillis: () -> Long,
        nowSeconds: () -> Long
    ): ResponseSigningState = ResponseSigningState(
        configuration,
        environment,
        logger,
        context = context,
        minimumNotBefore = minimumNotBefore,
        telemetry = ResponseSigningTelemetry(
            logger,
            intakeEndpoint?.let { ResponseSigningTelemetry.siteName(it) }.orEmpty(),
            sdkVersion
        ),
        elapsedRealtimeMillis = elapsedRealtimeMillis,
        nowSeconds = nowSeconds
    )
}
