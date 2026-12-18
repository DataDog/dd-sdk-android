/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

/**
 * Determines when a precomputed client completes an evaluation context operation.
 * @property clientReadyOn the configuration source that can complete readiness
 */
class ConfigurationLoadingPolicy @JvmOverloads constructor(
    val clientReadyOn: ClientReadyOn = ClientReadyOn.FETCH
) {
    /** The configuration source that can complete readiness. */
    enum class ClientReadyOn {
        /** Wait for the existing fetch and recovery path. */
        FETCH,

        /** Accept eligible cached configuration while the fetch continues. */
        CONFIGURATION
    }

    companion object {
        /** The default policy, which waits for the fetch and recovery path. */
        @JvmField
        val DEFAULT: ConfigurationLoadingPolicy = ConfigurationLoadingPolicy()
    }
}
