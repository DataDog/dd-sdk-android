/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.libddrc

import okhttp3.Headers
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.File

/** Runs on the host JVM against the host build of the Rust crate (`cargoHostBuild`). */
internal class VectorsJvmTest {

    private val dir = File(checkNotNull(System.getProperty("fixtures.dir")))
    private val root = File(dir, "certs/root.der").readBytes()

    @Test
    fun `M match libdd-rc W verify() { all vectors }`() {
        val results = VectorRunner { File(dir, it).readBytes() }.runAll()
        val failed = VectorRunner.report(results, ::println)
        assertThat(results).hasSize(20)
        assertThat(failed).isEmpty()
    }

    @Test
    fun `M throw W constructor() { bad roots or hostname }`() {
        assertThatThrownBy {
            SignedPayloadVerifier(emptyList(), HOST)
        }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { SignedPayloadVerifier(listOf(byteArrayOf(1)), HOST) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { SignedPayloadVerifier(listOf(root), "not a hostname") }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `M return missing-proof W LibddRcResponseVerifier verify() { no headers }`() {
        SignedPayloadVerifier(listOf(root), HOST).use {
            assertThat(
                LibddRcResponseVerifier(it).verify(byteArrayOf(), Headers.headersOf())
            ).isEqualTo("missing-proof")
        }
    }

    @Test
    fun `M reject W verify() { malformed envelope, then closed }`() {
        val verifier = SignedPayloadVerifier(listOf(root), HOST)
        val result = verifier.verify(byteArrayOf(1), byteArrayOf(0x0a, 5, 1)) as VerifyResult.Rejected
        assertThat(result.kind).isEqualTo(VerifyResult.Kind.MALFORMED_ENVELOPE)
        verifier.close()
        verifier.close()
        assertThatThrownBy {
            verifier.verify(byteArrayOf(), byteArrayOf())
        }.isInstanceOf(IllegalStateException::class.java)
    }

    private companion object {
        const val HOST = "config.datadoghq.com"
    }
}
