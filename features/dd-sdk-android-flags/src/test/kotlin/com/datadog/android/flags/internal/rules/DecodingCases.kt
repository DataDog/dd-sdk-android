/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

/**
 * The decoding cases of `rules/decoding-cases.tsv`, which the iOS SDK also checks: each one gives the same result with
 * both SDK decoders.
 */
internal object DecodingCases {

    class Case(val name: String, val bytes: ByteArray, val isAccepted: Boolean) {
        override fun toString(): String = name
    }

    val all: List<Case> by lazy { load() }

    private fun load(): List<Case> {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream(FILE)) { "Missing $FILE" }
        return stream.bufferedReader().useLines { lines ->
            lines.filter { it.isNotEmpty() && !it.startsWith("#") }.map(::parse).toList()
        }
    }

    private fun parse(line: String): Case {
        val (verdict, name, hex) = line.split('\t')
        check(verdict == ACCEPTED || verdict == REJECTED) { "Unexpected verdict in: $line" }
        val bytes = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(HEX_RADIX).toByte() }
        return Case(name, bytes, verdict == ACCEPTED)
    }

    private const val FILE = "rules/decoding-cases.tsv"
    private const val ACCEPTED = "accepted"
    private const val REJECTED = "rejected"
    private const val HEX_RADIX = 16
}
