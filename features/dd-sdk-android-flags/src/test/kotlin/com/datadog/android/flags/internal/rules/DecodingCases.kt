/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.google.gson.JsonParser

/**
 * The shared decoding vectors of ffe-system-test-data (`ufc-protobuf-decoding/decoding-vectors.json`), fetched at the
 * commit pinned in `ci/feature-flags-precomputed-fixtures.json`. The expected outcome of each vector is the outcome of
 * SwiftProtobuf 1.41.0, and the iOS SDK checks the same vectors.
 */
internal object DecodingCases {

    class Case(val name: String, val bytes: ByteArray, val isAccepted: Boolean) {
        override fun toString(): String = name
    }

    val all: List<Case> by lazy { load() }

    private fun load(): List<Case> {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream(FILE)) {
            "Missing $FILE: run the pullFeatureFlagsFixtures task"
        }
        val vectors = stream.bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
        return vectors.getAsJsonArray("cases").map { element ->
            val case = element.asJsonObject
            val name = case.get("name").asString
            val outcome = case.getAsJsonObject("expected").get("outcome").asString
            check(outcome == ACCEPTED || outcome == REJECTED) { "Unexpected outcome in: $name" }
            Case(name, hexBytes(case.get("input").asString), outcome == ACCEPTED)
        }
    }

    private fun hexBytes(hex: String): ByteArray {
        check(hex.length % 2 == 0) { "Odd hex length: $hex" }
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(HEX_RADIX).toByte() }
    }

    private const val FILE = "ufc-protobuf-decoding/decoding-vectors.json"
    private const val ACCEPTED = "accepted"
    private const val REJECTED = "rejected"
    private const val HEX_RADIX = 16
}
