/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.rules

import com.datadog.android.flags.openfeature.internal.rules.proto.Ufc
import com.google.protobuf.InvalidProtocolBufferException

/** The rules-based flags configuration, as the client rules endpoint serves it. */
internal typealias RulesConfiguration = Ufc.FlagsConfiguration

/** Decodes the protobuf body of the client rules endpoint, with the classes that protobuf-javalite generates. */
internal object RulesConfigurationDecoder {

    /**
     * Decodes a rules-based flags configuration. Unknown fields are skipped, so a newer backend schema does not break
     * this SDK version.
     * @param bytes the protobuf body of the client rules endpoint.
     * @return the configuration, or null if [bytes] is not a valid configuration.
     */
    fun decode(bytes: ByteArray): RulesConfiguration? {
        return try {
            Ufc.FlagsConfiguration.parseFrom(bytes)
        } catch (_: InvalidProtocolBufferException) {
            null
        } catch (@Suppress("TooGenericExceptionCaught") _: RuntimeException) {
            // The protobuf runtime can also throw unchecked exceptions, for example when R8 removed the fields that
            // it reads by reflection. The configuration is then unusable, but the app must not crash.
            null
        }
    }
}
