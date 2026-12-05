/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.VerifierImplementation
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat

/**
 * The verifier implementations of the conformance tests. [VerifierImplementation.RUST] runs only when Gradle gets
 * `-Pdd.flags.rustHostLibraryDir=<folder>` with the host build of `features/dd-sdk-android-flags-rust/rust/build.sh
 * --host`; then the core must load. A case in `response-signing-rust-gaps.json` must still diverge, so the list cannot
 * go stale. The instrumented test reads the same file.
 */
internal object RustTestCore {
    private const val PROPERTY = "dd.flags.rustHostLibraryDir"
    private const val GAPS = "response-signing-rust-gaps.json"

    val implementations: List<VerifierImplementation> =
        if (System.getProperty(PROPERTY).isNullOrEmpty()) {
            listOf(VerifierImplementation.NATIVE)
        } else {
            listOf(VerifierImplementation.NATIVE, VerifierImplementation.RUST)
        }

    fun source(implementation: VerifierImplementation): (() -> RustChainVerifier?)? = when (implementation) {
        VerifierImplementation.NATIVE -> null
        VerifierImplementation.RUST -> {
            {
                checkNotNull(RustChainVerifier.instance) {
                    "The Rust core does not load from ${System.getProperty(PROPERTY)}"
                }
            }
        }
    }

    private val gapFile: JsonObject by lazy {
        val stream = checkNotNull(RustTestCore::class.java.classLoader).getResourceAsStream(GAPS)
        JsonParser.parseString(checkNotNull(stream).use { it.readBytes() }.toString(Charsets.UTF_8)).asJsonObject
    }

    /** The known Rust gaps of one corpus (`feature-flags-v1` or `v1`) in `response-signing-rust-gaps.json`. */
    fun gaps(corpus: String): Set<String> = gapFile.getAsJsonObject(corpus).keySet()

    /** Asserts that [mismatch] (null when the case matches the corpus) agrees with the gap list. */
    fun check(id: String, implementation: VerifierImplementation, gaps: Set<String>, mismatch: String?) {
        if (implementation == VerifierImplementation.RUST && id in gaps) {
            assertThat(mismatch).describedAs("$id is a known Rust gap but now matches the corpus; remove it")
                .isNotNull()
        } else {
            assertThat(mismatch).describedAs(id).isNull()
        }
    }
}
