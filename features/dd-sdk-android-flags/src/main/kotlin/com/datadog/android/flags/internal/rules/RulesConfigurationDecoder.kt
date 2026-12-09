/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

/** The rules-based flags configuration, as the client rules endpoint serves it. */
internal typealias RulesConfiguration = UfcFlagsConfiguration

/** Decodes the protobuf body of the client rules endpoint, with the hand-written [UfcReader]. */
internal object RulesConfigurationDecoder {

    /**
     * Decodes a rules-based flags configuration. Unknown fields are skipped, so a newer backend schema does not break
     * this SDK version.
     * @param bytes the protobuf body of the client rules endpoint.
     * @return the configuration, or null if [bytes] is not a valid configuration.
     */
    fun decode(bytes: ByteArray): RulesConfiguration? {
        val reader = UfcReader(bytes)
        val configuration = UfcFlagsConfiguration.decode(reader)
        return if (reader.isMalformed) null else configuration
    }
}
